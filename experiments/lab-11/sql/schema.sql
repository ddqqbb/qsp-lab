-- A deliberately small semantic slice, not the formal production schema.
CREATE TABLE p_cycle (
 scope text PRIMARY KEY, account text NOT NULL, symbol text NOT NULL,
 entry_op text NOT NULL, state text NOT NULL CHECK(state IN ('ENDING','ENDED')),
 revision bigint NOT NULL, created_us bigint NOT NULL, started_us bigint,
 entered_us bigint NOT NULL, ended_us bigint, final_op text UNIQUE, snapshot_id text UNIQUE,
 initial_capital numeric NOT NULL, cash_capital numeric NOT NULL, cash_profit numeric NOT NULL,
 realized_profit numeric, realized_subtotal numeric NOT NULL, liability numeric,
 bnb_qty numeric NOT NULL, bnb_value numeric, units numeric NOT NULL,
 high_num numeric NOT NULL, high_den numeric NOT NULL,
 dd_num numeric NOT NULL, dd_den numeric NOT NULL,
 flow_summary text NOT NULL DEFAULT '[]',
 flow_evidence text NOT NULL DEFAULT 'synthetic fixture: no subsequent legal funding changes'
);
CREATE TABLE p_active (account text, symbol text, owner text, generation bigint NOT NULL,
 PRIMARY KEY(account,symbol));
CREATE TABLE s_runtime (scope text PRIMARY KEY, phase text NOT NULL, generation bigint NOT NULL,
 closure_evidence text, ended_us bigint, final_op text, historical_h numeric NOT NULL);
CREATE TABLE a_head (account text PRIMARY KEY, revision bigint NOT NULL, local_complete boolean NOT NULL,
 blocked boolean NOT NULL, unresolved text NOT NULL);
CREATE TABLE a_observation (id text PRIMARY KEY, account text NOT NULL, position text NOT NULL,
 asset text NOT NULL, total numeric, free numeric, locked numeric, observed_us bigint NOT NULL,
 coverage text NOT NULL);
CREATE TABLE t_request (id text PRIMARY KEY, scope text NOT NULL, account text NOT NULL,
 symbol text NOT NULL, client_id text UNIQUE, order_id text, side text NOT NULL,
 status text NOT NULL, possible_send boolean NOT NULL, unresolved boolean NOT NULL,
 requested numeric NOT NULL, filled numeric NOT NULL, fact_evidence text NOT NULL,
 UNIQUE(account,symbol,order_id));
CREATE TABLE t_cancel (id text PRIMARY KEY, target text NOT NULL REFERENCES t_request(id), result text NOT NULL);
CREATE TABLE p_asset (id text PRIMARY KEY, origin_scope text, owner text NOT NULL,
 asset text NOT NULL, qty numeric, evidence text NOT NULL);
CREATE TABLE p_source (id text PRIMARY KEY, origin_scope text NOT NULL, owner text NOT NULL,
 category text NOT NULL, remaining numeric, eligibility text NOT NULL);
CREATE TABLE p_reservation (id text PRIMARY KEY, request_id text UNIQUE NOT NULL,
 origin_scope text NOT NULL, owner text NOT NULL, asset text NOT NULL,
 remaining numeric, fixed numeric, fixed_set boolean NOT NULL DEFAULT false,
 source_id text, evidence text NOT NULL);
CREATE TABLE p_share (id text PRIMARY KEY, scope text NOT NULL, logical_buy text NOT NULL,
 qty numeric, cash_cost numeric, economic_cost numeric);
CREATE TABLE p_applied (root text PRIMARY KEY, origin_scope text NOT NULL,
 asset_id text NOT NULL REFERENCES p_asset(id), revision bigint NOT NULL, target numeric NOT NULL);
CREATE TABLE p_impact (id text PRIMARY KEY, origin_scope text NOT NULL, owner text NOT NULL,
 asset text NOT NULL, reason text NOT NULL);
CREATE TABLE p_snapshot (id text PRIMARY KEY, scope text UNIQUE NOT NULL, operation text UNIQUE NOT NULL,
 body jsonb NOT NULL);
CREATE FUNCTION immutable_snapshot() RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN RAISE EXCEPTION 'Frozen snapshot cannot be updated'; END $$;
CREATE TRIGGER prevent_snapshot_update BEFORE UPDATE ON p_snapshot FOR EACH ROW EXECUTE FUNCTION immutable_snapshot();
-- References only: no second fixed-amount authority, no copied order/Fill ledger.
CREATE TABLE t_legacy (id text PRIMARY KEY, request_id text UNIQUE NOT NULL REFERENCES t_request(id),
 reservation_id text UNIQUE NOT NULL REFERENCES p_reservation(id), operation text NOT NULL,
 ended_us bigint NOT NULL);
CREATE TABLE t_operation (id text PRIMARY KEY, scope text NOT NULL, command jsonb NOT NULL,
 result jsonb NOT NULL);
