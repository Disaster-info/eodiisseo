package com.disasterinfo.eodiisseo.ai.chat.adapter;
import com.disasterinfo.eodiisseo.ai.chat.ChatException;
import com.disasterinfo.eodiisseo.ai.chat.port.ChatOutboundConsentPort;
import com.disasterinfo.eodiisseo.auth.repository.OwnedDatabase;
import com.disasterinfo.eodiisseo.auth.service.SessionAccessService;
import com.disasterinfo.eodiisseo.auth.exception.ApiProblem;
import java.time.*;
import java.util.*;
import org.springframework.stereotype.Service;
import org.springframework.context.annotation.Profile;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.transaction.annotation.Transactional;

/** Consent is bounded by its verified granting session; logout/withdrawal/expiry invalidates it without auth hooks. */
@Service @Profile("!test")
public class ExternalAiConsentService implements ChatOutboundConsentPort {
    private final OwnedDatabase db; private final SessionAccessService sessions; private final Clock clock; private final boolean enabled;
    public ExternalAiConsentService(OwnedDatabase db,SessionAccessService sessions,Clock clock,
            @Value("${eodiisseo.ai.external-processing.enabled:${EODIISSEO_AI_EXTERNAL_PROCESSING_ENABLED:false}}") boolean enabled) {
        this.db=db;this.sessions=sessions;this.clock=clock;this.enabled=enabled;
    }
    public boolean permits(UUID member) {
        if(!enabled || member==null)return false;
        return validGrant(findConsent(member), member);
    }
    private Map<String,Object> findConsent(UUID member) {
        return db.one("select granted,granted_session_id from ai_external_consent where member_id=?",member);
    }
    private boolean validGrant(Map<String,Object> consent, UUID member) {
        if(consent==null || !Boolean.TRUE.equals(consent.get("granted")) || consent.get("granted_session_id")==null)return false;
        try {sessions.requireActiveSession(member,(UUID)consent.get("granted_session_id"));return true;}
        catch(ApiProblem denied){return false;}
    }
    public record Status(boolean hasRecord, boolean consented, boolean explicitlyDenied, boolean processingEnabled) {}

    public Status status(UUID member, UUID session) {
        // A stale granting session is a normal status. Keep its failed session check
        // outside any shared transaction so it cannot mark the status read rollback-only.
        try { sessions.requireActiveSession(member, session); }
        catch(ApiProblem denied) { throw invalidSession(); }
        var row = findConsent(member);
        return new Status(row != null, validGrant(row, member),
                row != null && Boolean.FALSE.equals(row.get("granted")), enabled);
    }

    @Transactional
    public Status update(UUID member, UUID session, boolean granted) {
        try { record(member, session, granted); }
        catch(ApiProblem denied) { throw invalidSession(); }
        return new Status(true, granted, !granted, enabled);
    }

    private static ChatException invalidSession() {
        return new ChatException(ChatException.Reason.UNAUTHENTICATED, "An active service session is required.");
    }
    /** Explicit refusal/revocation forbids new local records too; absent outbound consent keeps the existing local-only fallback policy. */
    public boolean localPersistenceRevoked(UUID member){
        if(member==null)return true;var row=db.one("select granted from ai_external_consent where member_id=?",member);
        return row!=null&&!Boolean.TRUE.equals(row.get("granted"));
    }
    @Transactional public void record(UUID member,UUID session,boolean granted) {
        sessions.runWithActiveSession(member,session,()->db.update("""
            insert into ai_external_consent(member_id,granted,changed_at,granted_session_id) values(?,?,?,?)
            on conflict(member_id) do update set granted=excluded.granted,changed_at=excluded.changed_at,
                granted_session_id=excluded.granted_session_id
            """,member,granted,clock.instant(),granted?session:null));
    }
    /** Explicit owned-data cleanup only. The authentication owner has not connected a lifecycle callback. */
    @Transactional public void discardOnWithdrawal(UUID member) {db.update("delete from ai_external_consent where member_id=?",member);}
}
