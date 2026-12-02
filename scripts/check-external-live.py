"""Local HTTP/MySQL/RabbitMQ acceptance. Creates one idempotent demo order; no provider calls."""
import base64,json,pathlib,time,urllib.request
ROOT=pathlib.Path(__file__).resolve().parents[1]
BASE="http://127.0.0.1:8793"

def call(path,body=None):
    headers={"Authorization":"Basic "+base64.b64encode(b"north:TakeawayDemo!2026").decode(),"X-Takeaway-Local":"1"}
    if body is not None:headers["Content-Type"]="application/json"
    request=urllib.request.Request(BASE+path,headers=headers,data=json.dumps(body).encode() if body is not None else None)
    with urllib.request.urlopen(request,timeout=10) as response:return json.load(response)

info=call("/api/public/integrations")
assert info["messaging"]=="rabbitmq" and info["payment"]["mode"]=="simulation_only"
for asset in ("/integrations.html","/integrations.js","/integrations.css"):
    with urllib.request.urlopen(BASE+asset,timeout=5) as response:assert len(response.read())>300
order=call("/api/orders",{"items":[{"sku":"N01","quantity":1}],"requestKey":"external-acceptance-20261201-v1","simulateTimeout":False})
oid=order["order_id"]
for _ in range(60):
    messaging=call("/api/merchant/integrations/messaging")
    found=[row for row in messaging["notifications"] if row["order_id"]==oid]
    if found:break
    time.sleep(.2)
else:raise AssertionError("Actual RabbitMQ consumer did not create MySQL notification")
assert len(found)==1
outbox=[{key.lower():value for key,value in row.items()} for row in call("/api/outbox")]
events=[row for row in outbox if oid in row["payload"]]
assert len(events)==1 and events[0]["status"]=="SENT"
ledger=call("/api/merchant/stock-reconciliation")
assert ledger["mismatches"]==0
report={"integration":info,"order":order,"outbox":events,"consumer_notifications":found,"runtime":call("/api/merchant/system"),"checks":{"actual_mysql":True,"actual_rabbitmq_consumer_projection":True,"one_notification":True,"publisher_confirmed":True,"stock_ledger_matches":True,"integration_assets_http":True},"alipay_platform_calls":0,"deepseek_model_calls":0}
(ROOT/"docs/external").mkdir(exist_ok=True)
(ROOT/"docs/external/live-mysql-rabbitmq.json").write_text(json.dumps(report,ensure_ascii=False,indent=2),encoding="utf-8")
print(json.dumps({"order_id":oid,"checks":report["checks"],"payment_sandbox_configured":info["payment"]["sandbox_configured"]},ensure_ascii=False))
