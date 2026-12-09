-- LAB-14 synthetic slices of existing owner records, not a production migration.
-- No exchange connector, wallet, second balance ledger, or asynchronous repair.
CREATE TABLE public_capital (
  account text PRIMARY KEY,
  unallocated numeric NOT NULL,
  actual_usdt numeric NOT NULL,
  occupied numeric NOT NULL CHECK (occupied >= 0),
  complete boolean NOT NULL,
  revision bigint NOT NULL,
  evidence text NOT NULL
);
CREATE TABLE run_capital (
  scope text PRIMARY KEY,
  purpose text NOT NULL CHECK (purpose IN ('REAL','SHADOW','BACKTEST')),
  account text REFERENCES public_capital,
  symbol text NOT NULL,
  lifecycle text NOT NULL CHECK (lifecycle IN ('NEW','PENDING_START','STARTED','ENDING','ENDED')),
  principal numeric NOT NULL,
  profit numeric NOT NULL,
  pending numeric NOT NULL,
  principal_occupied numeric NOT NULL CHECK (principal_occupied >= 0),
  profit_occupied numeric NOT NULL CHECK (profit_occupied >= 0),
  base_value numeric NOT NULL,
  liability numeric NOT NULL,
  no_non_cash_or_responsibility boolean NOT NULL,
  complete boolean NOT NULL,
  nav_evidence boolean NOT NULL,
  price_valid_until bigint NOT NULL, -- trusted required valuation expiry; MAX_BIGINT if no price dependency
  units text NOT NULL,
  nav text NOT NULL,
  high text NOT NULL,
  max_dd text NOT NULL,
  zero_anchor boolean NOT NULL,
  risk_latched boolean NOT NULL,
  drawdown_limit text NOT NULL,
  revision bigint NOT NULL,
  evidence text NOT NULL,
  CHECK ((purpose='REAL') = (account IS NOT NULL))
);
-- Only the REAL initial-capital slice is exercised here; simulation lifecycle is an input boundary.
CREATE UNIQUE INDEX active_scope ON run_capital(account,symbol)
  WHERE purpose='REAL' AND lifecycle NOT IN ('NEW','ENDED');
CREATE TABLE funding_source (
  source_id text PRIMARY KEY,
  account text NOT NULL REFERENCES public_capital,
  origin_root text NOT NULL,
  origin_component text NOT NULL,
  origin_scope text,
  asset text NOT NULL,
  category text NOT NULL,
  remaining numeric NOT NULL, -- signed deficits remain visible; never silently clamp storage
  occupied numeric NOT NULL CHECK (occupied >= 0),
  complete boolean NOT NULL,
  revision bigint NOT NULL,
  UNIQUE(account,origin_root,origin_component)
);
CREATE INDEX source_account ON funding_source(account,source_id);
-- Existing operation result + initialization/authorization root + required NAV evidence,
-- combined here into one row. INITIAL_BASELINE is not an AUTHORIZATION_FLOW.
CREATE TABLE funding_operation (
  scope text NOT NULL REFERENCES run_capital,
  operation_id text NOT NULL,
  canonical_request text NOT NULL,
  root_kind text NOT NULL,
  amount numeric NOT NULL,
  e_before text NOT NULL,
  e_after text NOT NULL,
  u_before text NOT NULL,
  u_after text NOT NULL,
  v_before text NOT NULL,
  v_after text NOT NULL,
  h_before text NOT NULL,
  h_after text NOT NULL,
  max_dd text NOT NULL,
  risk_latched boolean NOT NULL,
  evidence text NOT NULL,
  receipt text NOT NULL,
  PRIMARY KEY(scope,operation_id)
);
CREATE TABLE funding_allocation (
  scope text NOT NULL,
  operation_id text NOT NULL,
  source_id text NOT NULL REFERENCES funding_source,
  amount numeric NOT NULL, -- positive claim, negative release; relationship only, not another balance
  PRIMARY KEY(scope,operation_id,source_id),
  FOREIGN KEY(scope,operation_id) REFERENCES funding_operation DEFERRABLE INITIALLY DEFERRED
);
