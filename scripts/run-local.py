"""Local launcher. Python is used only for bootstrapping, never for order handling."""
import argparse, hashlib, json, os, pathlib, shutil, socket, subprocess, sys, time, urllib.request
ROOT=pathlib.Path(__file__).resolve().parents[1]
TOOLS=ROOT.parent/".tools"
def toolchain():
    java=next((p/"bin/java.exe" for p in (TOOLS/"jdk17").glob("*") if (p/"bin/java.exe").exists()),None)
    if java is None: java=pathlib.Path(os.environ.get("JAVA_HOME",""))/"bin/java.exe"
    if not java.exists(): raise RuntimeError("JDK 17 required; use JAVA_HOME or workspace .tools/jdk17")
    env=os.environ.copy();env["JAVA_HOME"]=str(java.parents[1]);env["PATH"]=str(java.parent)+os.pathsep+env.get("PATH","")
    env["MAVEN_OPTS"]="-Xmx1200m -Dfile.encoding=UTF-8 -Duser.language=en"
    return java,env
def maven(args,env):
    mvn=TOOLS/"maven/apache-maven-3.9.11/bin/mvn.cmd"
    if not mvn.exists(): raise RuntimeError("Workspace Maven missing; run mvn package using JDK 17")
    subprocess.run([str(mvn),"-s",str(TOOLS/"maven-settings.xml"),"-B","-ntp","-f",str(ROOT/"order-service/pom.xml"),*args],env=env,cwd=ROOT,check=True)

def sandbox_config(env,run):
    directory=run/"alipay"
    config=directory/"config.json"
    if config.exists():
        values=json.loads(config.read_text("utf-8"))
        app_id=values.get("ALIPAY_APP_ID")
        if app_id:
            if not isinstance(app_id,str) or not app_id.isdigit() or len(app_id)!=16:
                raise RuntimeError("Local sandbox APPID must be a 16-digit string")
            env["ALIPAY_APP_ID"]=app_id
    status={"app_id_configured":bool(env.get("ALIPAY_APP_ID")),"app_id_suffix":env.get("ALIPAY_APP_ID","")[-4:]}
    for name,filename in (("ALIPAY_PRIVATE_KEY","app-private.pem"),("ALIPAY_PUBLIC_KEY","alipay-public.pem")):
        local=directory/filename
        if not env.get(name) and not env.get(name+"_FILE") and local.is_file():
            env[name+"_FILE"]=str(local)
        path=env.get(name+"_FILE")
        status[name.lower()+"_configured"]=bool(env.get(name," ").strip()) or bool(path and pathlib.Path(path).is_file() and pathlib.Path(path).stat().st_size>0)
    status["provider_request_sent"]=False
    return status
def main():
    ap=argparse.ArgumentParser();ap.add_argument("--port",type=int,default=8793);ap.add_argument("--profile",choices=["mysql","h2"],default="mysql");ap.add_argument("--review",action="store_true");ap.add_argument("--build",action="store_true");ap.add_argument("--test-mysql",action="store_true");ap.add_argument("--test-rabbit",action="store_true");ap.add_argument("--rabbitmq",action="store_true");ap.add_argument("--sandbox",action="store_true");ap.add_argument("--check-sandbox-config",action="store_true");ap.add_argument("--foreground",action="store_true");a=ap.parse_args()
    java,env=toolchain();run=ROOT/".runtime";run.mkdir(exist_ok=True)
    if os.name=="nt":
        import winreg
        with winreg.OpenKey(winreg.HKEY_CURRENT_USER,"Environment") as user_environment:
            for name in ("ALIPAY_APP_ID","ALIPAY_PRIVATE_KEY","ALIPAY_PUBLIC_KEY","ALIPAY_PRIVATE_KEY_FILE","ALIPAY_PUBLIC_KEY_FILE"):
                try:
                    value,_=winreg.QueryValueEx(user_environment,name)
                    if value: env[name]=value
                except FileNotFoundError: pass
    if a.sandbox or a.check_sandbox_config:
        status=sandbox_config(env,run)
        if a.check_sandbox_config:
            print(json.dumps(status));return
    if a.rabbitmq or a.test_rabbit:
        subprocess.run([sys.executable,str(ROOT/"scripts/bootstrap-broker.py")],check=True)
        broker_secret=json.loads((run/"broker-secrets.json").read_text("utf-8"))
        env["TAKEAWAY_RABBIT_USER"]=broker_secret["username"];env["TAKEAWAY_RABBIT_PASSWORD"]=broker_secret["password"]
        env["TAKEAWAY_MESSAGING_MODE"]="rabbitmq"
    if a.test_rabbit:
        maven(["-Dtest=RabbitMqIT","test"],env);return
    if a.sandbox: env["TAKEAWAY_PAYMENT_MODE"]="alipay-sandbox"
    if a.profile=="mysql" or a.test_mysql:
        subprocess.run([sys.executable,str(ROOT/"scripts/bootstrap-services.py")],check=True)
        secrets=json.loads((run/"secrets.json").read_text("utf-8"));password=secrets["app_password"]
        env["TAKEAWAY_DB_USER"]="takeaway_app";env["TAKEAWAY_DB_PASSWORD"]=password
    if a.test_mysql:
        env["TAKEAWAY_TEST_DB_PASSWORD"]=password
        env["TAKEAWAY_TEST_DB_URL"]="jdbc:mysql://127.0.0.1:13316/takeaway_v3_test?connectionTimeZone=UTC&forceConnectionTimeZoneToSession=true&useSSL=false&allowPublicKeyRetrieval=true"
        maven(["-Dtest=MySqlCommerceIT","test"],env);return
    jar=ROOT/"order-service/target/order-service-0.3.0.jar"
    if a.build or not jar.exists(): maven(["package"],env)
    db="takeaway_sandbox" if a.sandbox else ("takeaway_v3_review" if a.review else "takeaway_v3")
    env["TAKEAWAY_RABBIT_NAMESPACE"]="takeaway."+db.replace("_","-")+"."+str(a.port)
    if a.profile=="mysql":
        env["SPRING_PROFILES_ACTIVE"]="mysql"
        env["TAKEAWAY_DB_URL"]="jdbc:mysql://127.0.0.1:13316/"+db+"?connectionTimeZone=UTC&forceConnectionTimeZoneToSession=true&useSSL=false&allowPublicKeyRetrieval=true"
    else:
        env.pop("SPRING_PROFILES_ACTIVE",None)
        env["SPRING_DATASOURCE_URL"]="jdbc:h2:file:./data/"+db+";MODE=MySQL;DB_CLOSE_ON_EXIT=FALSE;LOCK_TIMEOUT=15000"
    with socket.socket() as probe:
        if probe.connect_ex(("127.0.0.1",a.port))==0:
            try:
                with urllib.request.urlopen(f"http://127.0.0.1:{a.port}/api/public/info",timeout=2) as response: info=json.load(response)
                if info.get("project")=="takeaway-lab" and info.get("version")=="0.3.0":
                    with urllib.request.urlopen(f"http://127.0.0.1:{a.port}/api/public/integrations",timeout=2) as response: integration=json.load(response)
                    if a.rabbitmq and integration.get("messaging")!="rabbitmq": raise RuntimeError("Existing service does not enable RabbitMQ; restart the owned process or use another port.")
                    if a.sandbox and integration.get("payment",{}).get("mode")!="alipay-sandbox": raise RuntimeError("Existing service does not enable sandbox; use another port or restart it.")
                    print(f"Takeaway v0.3 is already running: http://127.0.0.1:{a.port}/");return
            except Exception: pass
            raise RuntimeError(f"Port {a.port} is occupied. Existing process was left running; choose --port or stop the owned service.")
    # Run an immutable copy: Windows locks a running JAR, while Maven must replace target/.
    digest=hashlib.sha256(jar.read_bytes()).hexdigest()[:16]
    runtime_jar=run/f"app-{a.port}-{digest}.jar"
    if not runtime_jar.exists(): shutil.copyfile(jar,runtime_jar)
    args=[str(java),"-Xmx512m","-Duser.timezone=UTC","-Dfile.encoding=UTF-8","-jar",str(runtime_jar),"--server.port="+str(a.port)]
    if a.foreground: subprocess.run(args,env=env,cwd=ROOT/"order-service",check=True);return
    proc=subprocess.Popen(args,env=env,cwd=ROOT/"order-service",stdout=open(run/f"app-{a.port}.out.log","a",encoding="utf-8"),stderr=open(run/f"app-{a.port}.err.log","a",encoding="utf-8"),creationflags=subprocess.CREATE_NO_WINDOW)
    for _ in range(60):
        if proc.poll() is not None: raise RuntimeError("Application exited; inspect .runtime app logs")
        try:
            with socket.create_connection(("127.0.0.1",a.port),.5): break
        except OSError: time.sleep(.5)
    else: raise RuntimeError("Application startup timeout; inspect .runtime app logs")
    state={"pid":proc.pid,"port":a.port,"jar":str(runtime_jar),"source_jar":str(jar),"profile":a.profile,"database":db,"messaging":"rabbitmq" if a.rabbitmq else "local_simulation","payment":"alipay-sandbox" if a.sandbox else "simulation_only"}
    (run/f"app-{a.port}.json").write_text(json.dumps(state),encoding="utf-8")
    print(json.dumps({**state,"merchant":f"http://127.0.0.1:{a.port}/","customer":f"http://127.0.0.1:{a.port}/customer.html"}))
if __name__=="__main__": main()
