-- Offline maintenance role only. Never grant DELETE on audit_event to storage_runtime.
SELECT format($q$
  BEGIN;
  SELECT id FROM workspace WHERE id=%1$L FOR UPDATE;
  DELETE FROM audit_event a WHERE space_id=%1$L AND op_id IN (
    SELECT op_id FROM audit_event WHERE space_id=%1$L GROUP BY op_id
    HAVING max(occurred_at)<clock_timestamp()-interval '30 days'
       AND bool_or(outcome IN ('OK','FAILED','DENIED','COMPLETED','ABORTED','UNKNOWN'))
  );
  DELETE FROM api_token t WHERE space_id=%1$L AND closed_at<clock_timestamp()-interval '30 days'
    AND NOT EXISTS (SELECT FROM audit_event a WHERE a.space_id=t.space_id AND a.token_id=t.id);
  COMMIT;
$q$, id) FROM workspace ORDER BY id
\gexec
