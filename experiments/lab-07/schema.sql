-- LAB-07 isolated synthetic fixture schema; caller owns database/schema creation.
CREATE SCHEMA lab07;
SET LOCAL search_path=lab07;
CREATE TABLE owner_lock(kind text NOT NULL, identity text NOT NULL, PRIMARY KEY(kind,identity));
CREATE TABLE trusted_fact(
 root text NOT NULL, revision text NOT NULL, parent_revision text,
 source_ref text NOT NULL, source_revision text NOT NULL,
 gross numeric NOT NULL CHECK(gross>=0), fee numeric CHECK(fee>=0), cost numeric NOT NULL CHECK(cost>=0),
 successor_proof text NOT NULL, canonical text NOT NULL, PRIMARY KEY(root,revision),
 FOREIGN KEY(root,parent_revision) REFERENCES trusted_fact(root,revision));
CREATE TABLE economic_operation(
 op_id text PRIMARY KEY, root text NOT NULL, revision text NOT NULL,
 source_ref text NOT NULL, source_revision text NOT NULL, canonical text NOT NULL,
 epoch bigint NOT NULL DEFAULT 1 CHECK(epoch>0), FOREIGN KEY(root,revision) REFERENCES trusted_fact(root,revision));
CREATE TABLE application(
 root text PRIMARY KEY, current_revision text, known_mask text NOT NULL DEFAULT '', final_mask text NOT NULL DEFAULT '',
 applied_mask text NOT NULL DEFAULT '', unresolved text NOT NULL DEFAULT 'NOT_APPLIED');
CREATE TABLE component_target(
 root text NOT NULL REFERENCES application(root), component text NOT NULL, value numeric,
 known boolean NOT NULL, final boolean NOT NULL, revision text NOT NULL,
 PRIMARY KEY(root,component), CHECK(NOT final OR known), CHECK(known=(value IS NOT NULL)));
CREATE TABLE applied_component(
 root text NOT NULL REFERENCES application(root), component text NOT NULL, value numeric NOT NULL,
 revision text NOT NULL, PRIMARY KEY(root,component));
CREATE TABLE projection(
 root text PRIMARY KEY REFERENCES application(root), balance numeric NOT NULL DEFAULT 0,
 pending numeric, principal numeric, profit numeric, net_profit numeric,
 classification_trusted boolean NOT NULL DEFAULT false);
CREATE TABLE economic_receipt(
 id text PRIMARY KEY, op_id text NOT NULL UNIQUE REFERENCES economic_operation(op_id),
 root text NOT NULL, revision text NOT NULL, target_revision text NOT NULL,
 source_ref text NOT NULL, source_revision text NOT NULL, canonical text NOT NULL,
 status text NOT NULL, delta numeric NOT NULL, known_mask text NOT NULL,
 final_mask text NOT NULL, applied_mask text NOT NULL, unresolved text NOT NULL);
CREATE TABLE consumed(
 root text NOT NULL, revision text NOT NULL, source_ref text NOT NULL, source_revision text NOT NULL,
 target_revision text NOT NULL, known_mask text NOT NULL, applied_mask text NOT NULL, unresolved text NOT NULL,
 PRIMARY KEY(root,revision), FOREIGN KEY(root,revision) REFERENCES trusted_fact(root,revision));
CREATE TABLE economic_delivery(
 root text NOT NULL, revision text NOT NULL, transport_pending boolean NOT NULL DEFAULT true,
 ack_receipt text REFERENCES economic_receipt(id), PRIMARY KEY(root,revision),
 FOREIGN KEY(root,revision) REFERENCES trusted_fact(root,revision));
CREATE TABLE pending_impact(
 root text NOT NULL, revision text NOT NULL, processed boolean NOT NULL DEFAULT false,
 unresolved text NOT NULL DEFAULT 'UNAPPLIED', PRIMARY KEY(root,revision),
 FOREIGN KEY(root,revision) REFERENCES trusted_fact(root,revision));
CREATE VIEW audit_state AS SELECT a.root,a.current_revision,p.balance,
 (SELECT value FROM applied_component WHERE root=a.root AND component='GROSS') applied_gross,
 -(SELECT value FROM applied_component WHERE root=a.root AND component='FEE') applied_fee,
 p.pending applied_pending,p.principal applied_principal,p.profit applied_profit,p.net_profit applied_net_profit,
 (SELECT value FROM component_target WHERE root=a.root AND component='PENDING') current_pending,
 (SELECT value FROM component_target WHERE root=a.root AND component='PRINCIPAL') current_principal,
 (SELECT value FROM component_target WHERE root=a.root AND component='PROFIT') current_profit,
 (a.unresolved<>'') fee_unresolved,p.classification_trusted,
 a.known_mask,a.final_mask,a.applied_mask,a.unresolved,
 (SELECT count(*) FROM economic_receipt WHERE root=a.root) receipt_count,
 (SELECT count(*) FROM consumed WHERE root=a.root) consumed_count
 FROM application a JOIN projection p USING(root);
