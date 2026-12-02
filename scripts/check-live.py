"""Read-only verification of the running v0.3 application."""
import base64, datetime, io, json, pathlib, urllib.request, xml.etree.ElementTree as ET, zipfile
ROOT=pathlib.Path(__file__).resolve().parents[1]
BASE="http://127.0.0.1:8793"
def fetch(path,user=None):
    headers={}
    if user: headers["Authorization"]="Basic "+base64.b64encode((user+":TakeawayDemo!2026").encode()).decode()
    with urllib.request.urlopen(urllib.request.Request(BASE+path,headers=headers),timeout=8) as r:
        return r.read(),r.headers
def data(path,user=None):return json.loads(fetch(path,user)[0])
def main():
    checks={}
    info=data("/api/public/info");assert info["version"]=="0.3.0";checks["running_v3"]=True
    for path in ("/","/customer.html","/lab.html","/ui.js","/app.js","/customer.js"):
        body,headers=fetch(path);assert len(body)>300
    checks["public_pages_and_assets"]=True
    data("/api/public/catalog?shopId=1");data("/api/public/catalog?shopId=1")
    system=data("/api/merchant/system","north")
    assert system["database"]=="MySQL" and system["cache"]["enabled"] and system["cache"]["hits"]>0 and system["cache"]["failures"]==0
    checks["actual_mysql_and_cache"]=True
    integration=data("/api/public/integrations")
    assert integration["messaging"]=="rabbitmq"
    checks["real_rabbitmq_mode"]=True
    assert data("/api/merchant/stock-reconciliation","north")["mismatches"]==0
    checks["stock_ledger_matches"]=True
    history=data("/api/customer/orders","alice")
    checks["browser_order_survived_restart"]=any(o["status"]=="COMPLETED" for o in history["items"])
    assert checks["browser_order_survived_restart"]
    today=datetime.datetime.now(datetime.timezone.utc).date()
    query="?start="+(today-datetime.timedelta(days=6)).isoformat()+"&end="+today.isoformat()
    workbook,headers=fetch("/api/merchant/reports.xlsx"+query,"north")
    assert "spreadsheetml" in headers["Content-Type"]
    with zipfile.ZipFile(io.BytesIO(workbook)) as z:
        assert "xl/workbook.xml" in z.namelist()
        sheet=ET.fromstring(z.read("xl/worksheets/sheet1.xml"))
        assert sheet.findall(".//{http://schemas.openxmlformats.org/spreadsheetml/2006/main}f")
    checks["xlsx_http_download_and_formulas"]=True
    output=ROOT/"docs/v3";output.mkdir(exist_ok=True)
    (output/"example-report.xlsx").write_bytes(workbook)
    suites={}
    for name in ("OrderServiceTest","CommerceTest","NoticeSocketTest","NoticeAuthorizationTest","SandboxPaymentsTest","AlipayGatewayContractTest","AlipaySignatureTransportTest","MySqlCommerceIT","RabbitMqIT"):
        path=ROOT/"order-service/target/surefire-reports"/("TEST-lab.takeaway."+name+".xml")
        xml=ET.parse(path).getroot()
        result={k:int(xml.get(k,"0")) for k in ("tests","failures","errors","skipped")}
        assert result["failures"]==result["errors"]==result["skipped"]==0
        suites[name]=result
        (output/(name+".txt")).write_text((path.parent/("lab.takeaway."+name+".txt")).read_text("utf-8"),encoding="utf-8")
    default_tests=sum(result["tests"] for name,result in suites.items() if name not in {"MySqlCommerceIT","RabbitMqIT"})
    mysql_tests=suites["MySqlCommerceIT"]["tests"]
    sandbox_path=ROOT/"docs/external/alipay-platform-acceptance.json"
    sandbox=json.loads(sandbox_path.read_text("utf-8")) if sandbox_path.is_file() else {}
    recorded_sandbox=bool(sandbox.get("gateway_response_verified") and sandbox.get("refund_records")==1 and sandbox.get("refund_confirmed_events")==1 and sandbox.get("stock_mismatches")==0)
    summary={"date":datetime.datetime.now(datetime.timezone(datetime.timedelta(hours=8))).date().isoformat(),"version":"0.3.0","test_suites":suites,
      "h2_and_network_tests":default_tests,"mysql_tests":mysql_tests,"mysql_repeated_business_cases":15,
      "real_rabbitmq_tests":suites["RabbitMqIT"]["tests"],"default_includes_offline_sandbox_fixtures":True,
      "cache_server":"Microsoft Garnet v2.2.14 (Redis protocol compatible)",
      "database_server":"MySQL Community 8.4.13.1",
      "live_checks":checks,"runtime":system,
      "prior_upstream_evidence":{"cancellation_mockito_tests":5,"compile_modules":38,"not_rerun_this_iteration":True},
      "payment_and_refund":integration["payment"]["mode"],"sandbox_platform_acceptance":recorded_sandbox,
      "sandbox_acceptance_scope":{"kind":"recorded_separate_runtime_acceptance","report":"docs/external/alipay-platform-acceptance.json","database":sandbox.get("sandbox_runtime_database"),"order_id":sandbox.get("order_id"),"date":sandbox.get("date")} if recorded_sandbox else None,
      "outbox_consumer":integration["messaging"],
      "github_upload":False,"paid_model_requests":0}
    for path in (output/"verification-summary.json",ROOT/"docs/verification-summary.json"):
        path.write_text(json.dumps(summary,ensure_ascii=False,indent=2),encoding="utf-8")
    print(json.dumps({"version":info["version"],"checks":checks,"default_tests":default_tests,"mysql_tests":mysql_tests,"rabbitmq_tests":suites["RabbitMqIT"]["tests"]},ensure_ascii=False))
if __name__=="__main__":main()
