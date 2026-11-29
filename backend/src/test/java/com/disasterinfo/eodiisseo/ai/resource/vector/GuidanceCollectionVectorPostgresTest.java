package com.disasterinfo.eodiisseo.ai.resource.vector;

import com.disasterinfo.eodiisseo.ai.resource.adapter.DatabaseResourceApproval;
import com.disasterinfo.eodiisseo.ai.resource.adapter.JdbcOfficialResourceStore;
import com.disasterinfo.eodiisseo.ai.resource.entity.OfficialResourceDocument;
import com.disasterinfo.eodiisseo.auth.repository.OwnedDatabase;
import java.net.URI;
import java.sql.Timestamp;
import java.time.*;
import java.util.*;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import tools.jackson.databind.json.JsonMapper;
import static org.junit.jupiter.api.Assertions.*;

/** Synthetic reviewed text only, real Nomic and real pgvector in a disposable audit database. */
@EnabledIfEnvironmentVariable(named="EODIISSEO_GUIDANCE_COLLECTION_VECTOR_TEST",matches="true")
class GuidanceCollectionVectorPostgresTest {
    @Test void reviewedGroupIsScheduledAndStopsServingAfterRevocation() {
        String base="jdbc:postgresql://127.0.0.1:55433/";
        var admin=new JdbcTemplate(new DriverManagerDataSource(base+"postgres","eodiisseo_audit",""));
        String database="guidance_vector_"+UUID.randomUUID().toString().replace("-","");
        admin.execute("create database "+database);
        try {
            var ds=new DriverManagerDataSource(base+database,"eodiisseo_audit","");
            var sql=new JdbcTemplate(ds);
            var manager=new DataSourceTransactionManager(ds);
            sql.execute("create extension vector");
            Flyway.configure().dataSource(ds).locations("classpath:db/migration","classpath:db/owned-runtime","classpath:db/rag-vector")
                    .load().migrate();
            var store=new JdbcOfficialResourceStore(Optional.of(ds));
            Clock clock=Clock.systemUTC();
            Instant now=clock.instant().minusSeconds(1);
            var from=Timestamp.from(now);
            var until=Timestamp.from(now.plusSeconds(600));
            String sourceKey="SAFEKOREA_EARTHQUAKE";
            String url=sql.queryForObject("select source_url from guidance_collection_source where source_key=?",String.class,sourceKey);
            String body="테스트용 지진 행동요령입니다. 흔들리는 동안 탁자 아래에서 몸을 보호하세요.";
            String hash=EmbeddingPort.sha(body);
            var doc=store.append(new OfficialResourceDocument(UUID.randomUUID(),"행정안전부","지진 테스트",url,"TEST",body,now));
            UUID resource=doc.getResourceId();
            UUID group=UUID.randomUUID();
            sql.update("insert into guidance_collection_raw values(?,?,?,?)",sourceKey,hash,new byte[]{42},from);
            sql.update("""
                    insert into guidance_collection_revision values(?,?,?,?,null,'[0]'::jsonb,'[]'::jsonb)
                    """,resource,sourceKey,hash,hash);
            sql.update("""
                    insert into owned_resource_import(resource_id,source_url,content_sha256,raw_body,media_type,
                        fetched_at,expires_at,automatic) values(?,?,?,?,?,?,?,true)
                    """,resource,url,hash,new byte[]{42},"text/html",from,until);
            sql.update("update guidance_collection_source set enabled=true,current_resource_id=?,body_sha256=? where source_key=?",
                    resource,hash,sourceKey);
            var approvals=new DatabaseResourceApproval(new OwnedDatabase(sql),clock,null,null);
            var config=new RagVectorConfiguration();
            var pipeline=config.approvedRagPipeline(store,approvals,sql,manager,clock,
                    URI.create("http://127.0.0.1:11434"),System.getenv("EODIISSEO_AI_VECTOR_MODEL_DIGEST"),0.8,"PT10S");
            var worker=config.rankedRagIndex(pipeline,sql,clock,manager,store,approvals);
            worker.indexApprovedPlans();
            assertEquals(0L,sql.queryForObject("select count(*) from rag_vector_embedding",Long.class));

            sql.update("""
                    update guidance_collection_source set rights_evidence='SYNTHETIC TEST ONLY',rights_valid_until=? where source_key=?
                    """,until,sourceKey);
            sql.update("""
                    insert into ai_resource_review(resource_id,revision_fingerprint,source_organization,source_url,reviewed_at,
                        valid_until,approved_public_ai_evidence,evidence_reference,injection_reviewed)
                    values(?,?,?,?,?,?,true,'SYNTHETIC TEST ONLY',true)
                    """,resource,doc.revisionFingerprint(),doc.getAgencyName(),url,from,until);
            String selection=JsonMapper.builder().build().writeValueAsString(
                    List.of(Map.of("ordinal",0,"sha256",hash,"locator","test-paragraph","contextOnly",false)));
            sql.update("""
                    insert into guidance_collection_group_review(group_id,resource_id,body_sha256,section_path,paragraphs,
                        reviewed_by,reviewed_at,valid_until) values(?,?,?,'["test"]'::jsonb,?::jsonb,'TEST',?,?)
                    """,group,resource,hash,selection,from,until);
            worker.indexApprovedPlans();
            worker.indexApprovedPlans();
            assertEquals("READY",sql.queryForObject("select state from rag_vector_work where group_id=?",String.class,group));
            assertEquals(768,sql.queryForObject("select vector_dims(embedding) from rag_vector_embedding",Integer.class));
            var sameText = new RagChunkGroup.Paragraph(UUID.randomUUID(),1,body,hash,"next-revision",false);
            var model = new EmbeddingPort.Model(LocalOllamaEmbedding.NOMIC_MODEL,
                    System.getenv("EODIISSEO_AI_VECTOR_MODEL_DIGEST"),768,2048,LocalOllamaEmbedding.NOMIC_INPUT_VERSION);
            assertEquals(768,new PgVectorBackend(sql).reuse(sameText,model).orElseThrow().length);
            assertTrue(new PgVectorBackend(sql).reuse(new RagChunkGroup.Paragraph(UUID.randomUUID(),1,
                    body+" 추가 문장.",EmbeddingPort.sha(body+" 추가 문장."),"next-revision",false),model).isEmpty());
            var query="지진이 나면 어떻게 행동하나요?";
            assertEquals(1,pipeline.approvedVectorSearch().search(query).resources().size());
            assertEquals(1,pipeline.approvedHybridSearch().search("지진 행동요령").resources().size());
            assertTrue(pipeline.approvedHybridSearch().search("호우 행동요령").resources().isEmpty());
            assertTrue(pipeline.approvedHybridSearch().search("지진 보험료는 어떻게 계산하나요?").resources().isEmpty());
            sql.update("update guidance_collection_group_review set revoked_at=now() where group_id=?",group);
            assertTrue(pipeline.approvedVectorSearch().search(query).resources().isEmpty());
            sql.update("update guidance_collection_source set rights_valid_until=now() where source_key=?",sourceKey);
            assertTrue(approvals.findApproval(resource).isEmpty());
        } finally {
            admin.execute("drop database "+database+" with (force)");
        }
    }
}
