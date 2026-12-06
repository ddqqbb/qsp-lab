-- Independent psql connection, not an in-memory result object. Synthetic data only.
SET search_path TO lab07;
SELECT 'STATE',row_to_json(a)::text FROM audit_state a ORDER BY root;
SELECT 'OPERATION',op_id,root,revision,epoch FROM economic_operation ORDER BY op_id;
SELECT 'FACT',root,revision,parent_revision,source_ref,source_revision,gross,fee,cost FROM trusted_fact ORDER BY root,revision;
SELECT 'TARGET',root,component,value,known,final,revision FROM component_target ORDER BY root,component;
SELECT 'APPLIED',root,component,value,revision FROM applied_component ORDER BY root,component;
SELECT 'RECEIPT',id,op_id,root,revision,target_revision,status,delta,known_mask,final_mask,applied_mask,unresolved FROM economic_receipt ORDER BY op_id;
SELECT 'CONSUMED',root,revision,source_ref,source_revision,target_revision,known_mask,applied_mask,unresolved FROM consumed ORDER BY root,revision;
SELECT 'DELIVERY',root,revision,transport_pending,ack_receipt FROM economic_delivery ORDER BY root,revision;
SELECT 'IMPACT',root,revision,processed,unresolved FROM pending_impact ORDER BY root,revision;
