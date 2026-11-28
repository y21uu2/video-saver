import json, os, subprocess, threading, uuid, re, urllib.parse
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
OUT = os.environ.get("OUT", "/tmp/vs"); os.makedirs(OUT, exist_ok=True)
JOBS = {}
def run(jid, url):
    j = JOBS[jid]; d = os.path.join(OUT, jid); os.makedirs(d)
    try:
        p = subprocess.Popen(["yt-dlp","--no-playlist","--newline","-f","bv*[height<=720]+ba/b","--merge-output-format","mp4","-o",d+"/src.%(ext)s",url],stdout=subprocess.PIPE,stderr=subprocess.STDOUT,text=True)
        last = ""
        for l in p.stdout:
            last = l.strip(); m = re.search(r"(\d+(?:\.\d+)?)%", l)
            if m: j["progress"] = int(float(m.group(1)))
        p.wait()
        src = next((os.path.join(d,f) for f in os.listdir(d) if f.startswith("src.")), None)
        if (p.returncode or not src) and "tiktok.com" in url:
            import urllib.request
            import time
            UA = {"User-Agent": "Mozilla/5.0"}
            for _ in range(3):
                r = json.load(urllib.request.urlopen(urllib.request.Request("https://www.tikwm.com/api/?url="+urllib.parse.quote(url), headers=UA), timeout=30))
                if r.get("code") == 0: break
                time.sleep(2)
            if r.get("code") == 0:
                src = d+"/src.mp4"
                with urllib.request.urlopen(urllib.request.Request(r["data"]["play"], headers=UA), timeout=120) as f, open(src,"wb") as o: o.write(f.read())
                p.returncode = 0
        if p.returncode or not src: raise Exception(last[-200:] or "download failed")
        subprocess.run(["ffmpeg","-y","-loglevel","error","-i",src,"-vf","scale=-2:'min(720,ih)'","-c:v","libx264","-preset","veryfast","-crf","27","-c:a","aac","-b:a","96k","-movflags","+faststart",d+"/out.mp4"],check=True)
        j["file"] = d+"/out.mp4"; j["state"] = "done"; j["progress"] = 100
    except Exception as e:
        j["state"] = "error"; j["error"] = str(e)
class H(BaseHTTPRequestHandler):
    def send(self, o):
        b = json.dumps(o).encode(); self.send_response(200); self.send_header("Content-Type","application/json"); self.end_headers(); self.wfile.write(b)
    def do_GET(self):
        u = urllib.parse.urlparse(self.path); q = urllib.parse.parse_qs(u.query)
        if u.path == "/start":
            jid = uuid.uuid4().hex[:10]; JOBS[jid] = {"state":"running","progress":0}
            threading.Thread(target=run,args=(jid,q["url"][0]),daemon=True).start(); self.send({"id":jid})
        elif u.path == "/status":
            j = JOBS.get(q.get("id",[""])[0]); self.send({k:v for k,v in (j or {"state":"error","error":"unknown id"}).items() if k!="file"})
        elif u.path == "/file":
            j = JOBS.get(q.get("id",[""])[0])
            if not j or j["state"]!="done": self.send_response(404); self.end_headers(); return
            self.send_response(200); self.send_header("Content-Type","video/mp4"); self.send_header("Content-Length",str(os.path.getsize(j["file"]))); self.end_headers()
            with open(j["file"],"rb") as f:
                while (c := f.read(65536)): self.wfile.write(c)
        else: self.send({"ok":True})
ThreadingHTTPServer(("0.0.0.0", int(os.environ.get("PORT","8080"))), H).serve_forever()
