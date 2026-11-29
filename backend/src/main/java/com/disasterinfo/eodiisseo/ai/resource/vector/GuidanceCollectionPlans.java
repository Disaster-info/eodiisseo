package com.disasterinfo.eodiisseo.ai.resource.vector;

import com.disasterinfo.eodiisseo.ai.resource.port.OfficialResourceStore;
import com.disasterinfo.eodiisseo.ai.resource.port.ResourceApprovalPort;
import java.sql.Timestamp;
import java.time.Clock;
import java.util.*;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.databind.json.JsonMapper;

/** Converts an explicit review of an exact collected revision into a regular RAG plan. */
final class GuidanceCollectionPlans {
    private static final JsonMapper JSON = JsonMapper.builder().build();
    private final JdbcTemplate sql;
    private final TransactionTemplate tx;
    private final OfficialResourceStore resources;
    private final ResourceApprovalPort approvals;
    private final Clock clock;

    GuidanceCollectionPlans(JdbcTemplate sql, PlatformTransactionManager transactions,
            OfficialResourceStore resources, ResourceApprovalPort approvals, Clock clock) {
        this.sql = sql;
        this.tx = new TransactionTemplate(transactions);
        this.resources = resources;
        this.approvals = approvals;
        this.clock = clock;
    }

    void registerReviewed() {
        if (!Boolean.TRUE.equals(sql.queryForObject(
                "select to_regclass('guidance_collection_plan_binding') is not null",Boolean.class))) return;
        for (int i=0; i<3; i++) {
            if (!Boolean.TRUE.equals(tx.execute(status -> registerOne()))) break;
        }
    }

    private boolean registerOne() {
        var now = Timestamp.from(clock.instant());
        var rows = sql.queryForList("""
                select g.*,s.hazard,g.section_path::text sections,g.paragraphs::text selection
                from guidance_collection_group_review g
                join guidance_collection_revision r on r.resource_id=g.resource_id and r.body_sha256=g.body_sha256
                join guidance_collection_source s on s.source_key=r.source_key and s.current_resource_id=r.resource_id
                join ai_resource_review a on a.resource_id=r.resource_id
                join owned_resource_import i on i.resource_id=r.resource_id
                where g.plan_error is null and g.revoked_at is null and g.reviewed_at<=? and g.valid_until>?
                    and s.enabled and length(trim(s.rights_evidence))>0 and s.rights_valid_until>?
                    and a.revoked_at is null and a.approved_public_ai_evidence and a.injection_reviewed
                    and a.reviewed_at<=? and a.valid_until>? and i.expires_at>? and i.superseded_at is null
                    and not exists(select 1 from guidance_collection_plan_binding b where b.group_id=g.group_id)
                order by g.reviewed_at,g.group_id limit 1 for update of g skip locked
                """,now,now,now,now,now,now);
        if (rows.isEmpty()) return false;
        var review = rows.getFirst();
        UUID groupId = (UUID) review.get("group_id");
        UUID resourceId = (UUID) review.get("resource_id");
        var approval = approvals.findApproval(resourceId);
        if (approval.isEmpty()) {
            sql.update("update guidance_collection_group_review set plan_error='DOCUMENT_RECHECK_REQUIRED' where group_id=?",groupId);
            return true;
        }
        var doc = resources.findById(resourceId).orElseThrow();
        RagChunkGroup group;
        try {
            if (!EmbeddingPort.sha(doc.getContentText()).equals(review.get("body_sha256"))
                    || !doc.revisionFingerprint().equals(approval.orElseThrow().revisionFingerprint()))
                throw new IllegalArgumentException("REVISION_MISMATCH");
            var sections = JSON.readValue((String) review.get("sections"), String[].class);
            var selection = JSON.readValue((String) review.get("selection"), ReviewedParagraph[].class);
            var texts = RagChunkGroup.BOUNDARY.split(doc.getContentText());
            var paragraphs = new ArrayList<RagChunkGroup.Paragraph>();
            for (var entry : selection) {
                if (entry.ordinal() < 0 || entry.ordinal() >= texts.length) throw new IllegalArgumentException("INVALID_ORDINAL");
                paragraphs.add(new RagChunkGroup.Paragraph(UUID.randomUUID(), entry.ordinal(),
                        texts[entry.ordinal()], entry.sha256(), entry.locator(), entry.contextOnly()));
            }
            group = new RagChunkGroup(groupId, resourceId, doc.revisionFingerprint(), (String) review.get("hazard"),
                    List.of(sections), "official-html-v1", paragraphs);
            group.verify(doc);
        } catch (RuntimeException invalid) {
            sql.update("update guidance_collection_group_review set plan_error='INVALID_REVIEWED_GROUP' where group_id=?",groupId);
            return true;
        }
        int inserted = sql.update("""
                insert into rag_vector_plan(group_id,resource_id,revision_fingerprint,manifest_hash,manifest_json,
                    approved_by,approved_at,valid_until) values(?,?,?,?,?,?,?,?)
                on conflict(group_id) do nothing
                """,groupId,resourceId,group.fingerprint(),group.manifestHash(),JSON.writeValueAsString(group),
                review.get("reviewed_by"),review.get("reviewed_at"),review.get("valid_until"));
        if (inserted == 1) {
            sql.update("""
                    insert into guidance_collection_plan_binding
                    select group_id,?,to_jsonb(g)-'revoked_at'-'plan_error'
                    from guidance_collection_group_review g where group_id=?
                    """,group.manifestHash(),groupId);
        } else {
            sql.update("update guidance_collection_group_review set plan_error='GROUP_ID_CONFLICT' where group_id=?",groupId);
        }
        return true;
    }

    private record ReviewedParagraph(int ordinal, String sha256, String locator, boolean contextOnly) {}
}
