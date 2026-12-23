SET session_replication_role = replica;
CREATE FUNCTION pg_temp.k(text) RETURNS uuid LANGUAGE sql IMMUTABLE AS $$ SELECT md5($1)::uuid $$;
CREATE TEMP TABLE o AS SELECT r.workspace_id w, r.requested_by u, r.project_id p, r.environment_id e, r.id run, t.id test, t.requirement_id req, v.id version, v.requirement_version_id rv
  FROM test_runs r JOIN test_run_cases c ON c.test_run_id = r.id JOIN test_cases t ON t.id = c.test_case_id JOIN test_case_versions v ON v.id = c.test_case_version_id
  WHERE r.status = 'PASSED' ORDER BY r.queued_at, c.sequence_no LIMIT 1;
CREATE TEMP TABLE pr AS SELECT n, pg_temp.k('p' || n) id, pg_temp.k('e' || n) env FROM generate_series(1, 20) n;
INSERT INTO projects (id, workspace_id, project_key, name, status, owner_user_id, last_requirement_number, created_at, updated_at, last_run_number)
  SELECT id, w, 'PERF' || n, 'Measured project ' || n, 'ACTIVE', u, 30, now() - interval '365 days', now() - n * interval '1 day', 100 FROM pr, o;
INSERT INTO environments SELECT (jsonb_populate_record(x, jsonb_build_object('id', pr.env, 'project_id', pr.id))).* FROM environments x, pr, o WHERE x.id = o.e;
CREATE TEMP TABLE rq AS SELECT pr.id p, i n, pg_temp.k('q' || pr.n || '/' || i) id, pg_temp.k('qv' || pr.n || '/' || i) v FROM pr, generate_series(1, 30) i;
INSERT INTO requirements SELECT (jsonb_populate_record(x, jsonb_build_object('id', rq.id, 'project_id', rq.p, 'display_key', 'PERF-REQ-' || rq.n, 'created_at', now() - rq.n * interval '3 days'))).* FROM requirements x, rq, o WHERE x.id = o.req;
INSERT INTO requirement_versions SELECT (jsonb_populate_record(x, jsonb_build_object('id', rq.v, 'requirement_id', rq.id))).* FROM requirement_versions x, rq, o WHERE x.id = o.rv;
INSERT INTO acceptance_criteria SELECT (jsonb_populate_record(x, jsonb_build_object('id', pg_temp.k(rq.v || x.criterion_key), 'requirement_version_id', rq.v))).* FROM acceptance_criteria x, rq, o WHERE x.requirement_version_id = o.rv;
CREATE TEMP TABLE tc AS SELECT pr.id p, pr.env, i n, pg_temp.k('t' || pr.n || '/' || i) id, pg_temp.k('tv' || pr.n || '/' || i) v, rq.id req, rq.v rv
  FROM pr CROSS JOIN generate_series(1, 50) i JOIN rq ON rq.p = pr.id AND rq.n = 1 + i % 30;
INSERT INTO test_cases SELECT (jsonb_populate_record(x, jsonb_build_object('id', tc.id, 'project_id', tc.p, 'requirement_id', tc.req, 'display_key', 'PERF-TC-' || tc.n, 'updated_at', now() - tc.n * interval '1 day'))).* FROM test_cases x, tc, o WHERE x.id = o.test;
INSERT INTO test_case_versions SELECT (jsonb_populate_record(x, jsonb_build_object('id', tc.v, 'test_case_id', tc.id, 'requirement_version_id', tc.rv, 'environment_id', tc.env))).* FROM test_case_versions x, tc, o WHERE x.id = o.version;
INSERT INTO test_steps SELECT (jsonb_populate_record(x, jsonb_build_object('id', pg_temp.k(tc.v || x.step_key), 'test_case_version_id', tc.v))).* FROM test_steps x, tc, o WHERE x.test_case_version_id = o.version;
INSERT INTO test_case_criteria SELECT tc.v, pg_temp.k(tc.rv || 'AC-01') FROM tc;
CREATE TEMP TABLE rn AS SELECT pr.id p, pr.env, pr.n pn, i n, pg_temp.k('r' || pr.n || '/' || i) id, i % 4 = 0 bad, now() - (i * 3.6 + pr.n / 20.0) * interval '1 day' AS at FROM pr, generate_series(1, 100) i;
INSERT INTO test_runs SELECT (jsonb_populate_record(x, jsonb_build_object('id', rn.id, 'project_id', rn.p, 'environment_id', rn.env, 'execution_id', pg_temp.k('x' || rn.id), 'idempotency_key', rn.id, 'display_key', 'PERF' || rn.pn || '-RUN-' || rn.n,
  'status', CASE WHEN rn.bad THEN 'FAILED' ELSE 'PASSED' END, 'queued_at', rn.at, 'started_at', rn.at, 'completed_at', rn.at + interval '20 seconds'))).* FROM test_runs x, rn, o WHERE x.id = o.run;
CREATE TEMP TABLE rc AS SELECT rn.id r, rn.p, rn.at, s, rn.bad AND s = 1 bad, pg_temp.k('c' || rn.id || s) id, pg_temp.k('a' || rn.id || s) a, tc.id t, tc.v
  FROM rn CROSS JOIN generate_series(1, 5) s JOIN tc ON tc.p = rn.p AND tc.n = 1 + (rn.n * 5 + s) % 50;
INSERT INTO test_run_cases (id, test_run_id, test_case_id, test_case_version_id, sequence_no, status, attempt_count, failure_summary, started_at, completed_at, duration_ms)
  SELECT id, r, t, v, s, CASE WHEN bad THEN 'FAILED' ELSE 'PASSED' END, 1, CASE WHEN bad THEN 'The page shows something else.' END, at, at + interval '4 seconds', 4000 FROM rc;
INSERT INTO test_case_attempts (id, test_run_case_id, attempt_number, status, started_at, completed_at, duration_ms) SELECT a, id, 1, CASE WHEN bad THEN 'FAILED' ELSE 'PASSED' END, at, at + interval '4 seconds', 4000 FROM rc;
INSERT INTO test_step_results (id, attempt_id, step_key, sequence_no, action, status, started_at, duration_ms, expected_summary, actual_summary)
  SELECT pg_temp.k(a || 's' || n), a, 'S' || n, n, 'CLICK', 'PASSED', at, 300, 'The page is shown', 'It is shown' FROM rc CROSS JOIN generate_series(1, 6) n;
INSERT INTO failure_classifications (id, test_run_case_id, attempt_number, status, requested_at, completed_at, classification_id, category, reason, model_version, model_score, is_low_confidence, signals, input_feature_version, flaky_status, comparable_runs)
  SELECT pg_temp.k('f' || id), id, 1, 'COMPLETED', at, at, pg_temp.k('g' || id), (ARRAY['APPLICATION_BUG', 'TEST_SCRIPT_ERROR', 'ENVIRONMENT_FAILURE', 'NETWORK_FAILURE'])[1 + s % 4], 'SCORE_REACHED_THRESHOLD', 'measured', 0.8, false, '[]', 'features-2', 'INSUFFICIENT_HISTORY', 0 FROM rc WHERE bad;
INSERT INTO bug_reports (id, display_key, workspace_id, project_id, test_case_id, test_case_version_id, test_run_id, test_run_case_id, requirement_id, title, severity, priority, status, observed_behaviour, expected_behaviour, reproduction_steps, created_by, created_at, resolved_at, closed_at)
  SELECT pg_temp.k('b' || rc.id), 'PERF-BUG-' || row_number() OVER (), w, rc.p, rc.t, rc.v, rc.r, rc.id, tc.req, 'Something is wrong in the cart', 'HIGH', 'HIGH', 'OPEN', 'It is wrong.', 'It is right.', '["Open it"]', u, at, NULL, NULL
  FROM rc JOIN tc ON tc.v = rc.v CROSS JOIN o WHERE bad;
INSERT INTO audit_events (id, workspace_id, project_id, actor_id, entity_type, entity_id, action, correlation_id, created_at) SELECT pg_temp.k('au' || n), w, p, u, 'TEST_RUN', run, 'RUN_REQUESTED', run, now() - n * interval '20 minutes' FROM generate_series(1, 20000) n, o;
ANALYZE;
