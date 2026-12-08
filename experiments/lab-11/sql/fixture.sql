INSERT INTO p_cycle VALUES ('old','synthetic-account','BTCUSDT','entry-old','ENDING',7,
 1000000,2000000,3000000,NULL,NULL,NULL,1200,800,200,30,30,20,0.01,NULL,1000,3,2,1,10);
INSERT INTO p_active VALUES ('synthetic-account','BTCUSDT','old',4);
INSERT INTO s_runtime VALUES ('old','ENDING',9,'fixture: END_ENTRY local database paths fenced',NULL,NULL,115);
INSERT INTO a_head VALUES ('synthetic-account',5,true,false,'remote fee/unknown order remain protected');
INSERT INTO a_observation VALUES
 ('initial-usdt','synthetic-account','INITIAL','USDT',2000,1500,500,1000000,'known historical reference'),
 ('last-usdt','synthetic-account','LATEST','USDT',2000,1700,300,3000000,'last trusted, not current atomic account snapshot'),
 ('last-bnb','synthetic-account','LATEST','BNB',4,4,0,2900000,'historical reference');
INSERT INTO t_request VALUES
 ('buy','old','synthetic-account','BTCUSDT','client-buy','order-buy','BUY','PARTIAL',true,true,500,200,'synthetic accepted order; remaining 300'),
 ('unknown','old','synthetic-account','BTCUSDT','client-unknown',NULL,'BUY','UNKNOWN',true,true,50,0,'possible send; quantity uncertainty protected'),
 ('sell','old','synthetic-account','BTCUSDT','client-sell','order-sell','SELL','OPEN',true,true,1,0,'synthetic accepted sell'),
 ('done','old','synthetic-account','BTCUSDT','client-done','order-done','BUY','CLOSED',true,false,1,1,'fully resolved'),
 ('unsent','old','synthetic-account','BTCUSDT','client-unsent',NULL,'BUY','UNSENT_RELEASED',false,false,10,0,'TR-12 release already proved by fixture');
INSERT INTO t_cancel VALUES ('cancel-1','buy','UNKNOWN'),('cancel-2','buy','ACK_NOT_FINAL');
INSERT INTO p_asset VALUES
 ('public-cash',NULL,'PUBLIC','USDT',700,'original public asset'),
 ('old-cash','old','old','USDT',1000,'actual current cash; applied -200 already reflected'),
 ('old-base','old','old','BTC',2,'actual current base including tail'),
 ('other-cash','other','other','USDT',300,'unrelated run'),
 ('public-bnb',NULL,'PUBLIC','BNB',4,'public BNB never owned by old run');
INSERT INTO p_source VALUES
 ('principal','old','old','PRINCIPAL',800,'ACTIVE_OR_NEW'),
 ('profit','old','old','PROFIT',200,'BLOCKED_ACTIVE_PROFIT'),
 ('prior-profit','old','PUBLIC','PROFIT',50,'BLOCKED_ACTIVE_PROFIT'),
 ('spent-profit','old','PUBLIC','PROFIT',0,'BLOCKED_ACTIVE_PROFIT'),
 ('other-profit','other','PUBLIC','PROFIT',70,'BLOCKED_ACTIVE_PROFIT'),
 ('unknown-source','old','old','UNCLASSIFIED',NULL,'BLOCKED');
INSERT INTO p_reservation(id,request_id,origin_scope,owner,asset,remaining,source_id,evidence) VALUES
 ('reserve-buy','buy','old','old','USDT',300,'principal','500 original minus 200 consumed'),
 ('reserve-unknown','unknown','old','old','USDT',NULL,'principal','UNKNOWN: restrict dependent public USDT'),
 ('reserve-sell','sell','old','old','BTC',1,NULL,'one base unit still required');
INSERT INTO p_share VALUES
 ('share-1','old','logical-1',1.5,120,130),('share-2','old','logical-1',0.5,40,50);
INSERT INTO p_applied VALUES ('fill-buy:USDT','old','old-cash',1,-200);
INSERT INTO p_impact VALUES ('fee-gap','old','old','USDT','unresolved actual fee; retained public restriction');
