"""Start project-local MySQL and Redis-compatible Garnet; no Windows services."""
import json, pathlib, secrets, socket, subprocess, time
ROOT=pathlib.Path(__file__).resolve().parents[1]
TOOLS=ROOT.parent/".tools"
RUN=ROOT/".runtime"
MYSQL=TOOLS/"mysql/mysql-8.4.13.1-winx64/bin"
GARNET=TOOLS/"garnet/net10.0/GarnetServer.exe"
def alive(port):
    try:
        with socket.create_connection(("127.0.0.1",port),1): return True
    except OSError: return False
def wait(port,process):
    for _ in range(60):
        if alive(port): return
        if process.poll() is not None: raise RuntimeError(f"service {port} exited; inspect .runtime logs")
        time.sleep(.5)
    raise RuntimeError(f"service {port} startup timeout")
def launch(args,name):
    out=open(RUN/(name+".out.log"),"a",encoding="utf-8")
    err=open(RUN/(name+".err.log"),"a",encoding="utf-8")
    return subprocess.Popen([str(x) for x in args],cwd=RUN,stdout=out,stderr=err,creationflags=subprocess.CREATE_NO_WINDOW)
def main():
    RUN.mkdir(exist_ok=True)
    data=RUN/"mysql-data"
    secretpath=RUN/"secrets.json"
    state=json.loads(secretpath.read_text("utf-8")) if secretpath.exists() else {
        "root_password":secrets.token_hex(24),"app_password":secrets.token_hex(24)}
    secretpath.write_text(json.dumps(state),encoding="utf-8")
    proc={}
    if not data.exists():
        subprocess.run([str(MYSQL/"mysqld.exe"),"--no-defaults","--initialize-insecure",
          "--basedir="+str(MYSQL.parent),"--datadir="+str(data)],check=True,
          stdout=subprocess.DEVNULL,stderr=open(RUN/"mysql-init.log","w"),creationflags=subprocess.CREATE_NO_WINDOW)
    if not alive(13316):
        server=launch([MYSQL/"mysqld.exe","--no-defaults","--basedir="+str(MYSQL.parent),
          "--datadir="+str(data),"--port=13316","--bind-address=127.0.0.1","--mysqlx=OFF",
          "--default-time-zone=+00:00","--character-set-server=utf8mb4",
          "--collation-server=utf8mb4_0900_as_cs","--innodb-buffer-pool-size=128M",
          "--log-error="+str(RUN/"mysql-error.log")],"mysql")
        wait(13316,server);proc["mysql"]=server.pid
    config=RUN/"mysql-root.cnf"
    config.write_text("[client]\nuser=root\npassword="+(state["root_password"] if state.get("initialized") else "")+
       "\nhost=127.0.0.1\nport=13316\nprotocol=TCP\n",encoding="utf-8")
    sql=""
    if not state.get("initialized"):
        sql+=f"ALTER USER 'root'@'localhost' IDENTIFIED BY '{state['root_password']}';\n"
    for name in ("takeaway_v3","takeaway_v3_review","takeaway_v3_test","takeaway_sandbox"):
        sql+=f"CREATE DATABASE IF NOT EXISTS {name} CHARACTER SET utf8mb4 COLLATE utf8mb4_0900_as_cs;\n"
    sql+=f"CREATE USER IF NOT EXISTS 'takeaway_app'@'127.0.0.1' IDENTIFIED BY '{state['app_password']}';\n"
    for name in ("takeaway_v3","takeaway_v3_review","takeaway_v3_test","takeaway_sandbox"):
        sql+=f"GRANT ALL PRIVILEGES ON {name}.* TO 'takeaway_app'@'127.0.0.1';\n"
    result=subprocess.run([str(MYSQL/"mysql.exe"),"--defaults-extra-file="+str(config)],input=sql,text=True,capture_output=True,creationflags=subprocess.CREATE_NO_WINDOW)
    if result.returncode: raise RuntimeError("MySQL setup failed: "+result.stderr[:300])
    state["initialized"]=True
    secretpath.write_text(json.dumps(state),encoding="utf-8")
    config.write_text("[client]\nuser=root\npassword="+state["root_password"]+"\nhost=127.0.0.1\nport=13316\nprotocol=TCP\n",encoding="utf-8")
    if not alive(6388):
        cache=launch([GARNET,"--port","6388","--bind","127.0.0.1","--memory","128m","--index","8m","--page","1m","--segment","16m"],"garnet")
        wait(6388,cache);proc["garnet"]=cache.pid
    old=json.loads((RUN/"services.json").read_text()) if (RUN/"services.json").exists() else {}
    old.update(proc);(RUN/"services.json").write_text(json.dumps(old))
    print(json.dumps({"mysql":"127.0.0.1:13316","cache":"127.0.0.1:6388","cache_product":"Microsoft Garnet (Redis protocol)","credentials":".runtime/secrets.json (ignored)","started":proc}))
if __name__=="__main__": main()
