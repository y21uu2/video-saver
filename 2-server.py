#!/usr/bin/env python3
"""Video Saver server v4 (free, self-hosted). Needs yt-dlp + ffmpeg. See env vars below.
Env: PORT HOST(127.0.0.1) TOKEN | TOKEN_FILE  OUT  MAXMB(300) TTL(3600) MAXDISKMB(2048) RATE(e.g. 2M) UA DAILY(200) PER_CLIENT(3) PL_MAX(10)"""
import json, os, re, subprocess, threading, time, uuid, shutil, socket, ipaddress, queue, sqlite3, hmac, secrets, sys
import urllib.parse, urllib.request, urllib.error
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer

VERSION = 4; API = 1; START = time.time()
OUT = os.path.realpath(os.environ.get("OUT", "/tmp/vs")); os.makedirs(OUT, exist_ok=True)
HOST = os.environ.get("HOST", "127.0.0.1")
TOKEN_FILE = os.environ.get("TOKEN_FILE", "")
MAXB = int(os.environ.get("MAXMB", "300")) * 1048576
MAXDISK = int(os.environ.get("MAXDISKMB", "2048")) * 1048576
TTL = int(os.environ.get("TTL", "3600"))
RATE = os.environ.get("RATE", "")
UA_STR = os.environ.get("UA", "VideoSaverServer/4")
BROWSER_UA = {"User-Agent": "Mozilla/5.0 (X11; Linux x86_64) AppleWebKit/537.36 Chrome/120 Safari/537.36"}  # only for sites that block unknown agents (instagram embed, tikwm API)
DAILY = int(os.environ.get("DAILY", "200")); PER_CLIENT = int(os.environ.get("PER_CLIENT", "3")); PL_MAX = int(os.environ.get("PL_MAX", "10"))
QUALITY = {"best": 1080, "720": 720, "480": 480}
ALLOW = ("instagram.com","tiktok.com","x.com","twitter.com","t.co","facebook.com","fb.watch","fb.com","t.me","telegram.me","vimeo.com","youtube.com","youtu.be","reddit.com","redd.it","pinterest.com","pin.it","soundcloud.com","twitch.tv","dailymotion.com","snapchat.com","threads.net","likee.video")
ERR = {  # code -> (http, message)
 "BAD_URL": (400, "Invalid link."), "MISSING_URL": (400, "Missing url."), "UNSUPPORTED_SITE": (400, "This site is not supported."),
 "BLOCKED_HOST": (400, "This address is not allowed."), "UNAUTHORIZED": (401, "Wrong or missing token."), "NOT_FOUND": (404, "Not found."),
 "RATE_LIMIT": (429, "Too many requests, slow down."), "BUSY": (503, "Server busy, try again soon."), "DISK_FULL": (507, "Server storage is full."),
 "TOO_LARGE": (413, "Request too large."), "MISSING_TOOL": (503, "Server is missing yt-dlp or ffmpeg."), "BAD_PARAM": (400, "Bad parameter."),
 "YT_BLOCKED": (200, "YouTube blocks this server (datacenter IP). Use the WhatsApp route from a normal connection or run the server at home."),
 "REDDIT_BLOCKED": (200, "Reddit blocks this server. Try the post's direct video link or run the server at home."),
 "LOGIN_REQUIRED": (200, "This content is private or needs a login. Only public posts work."),
 "DRM": (200, "This video is DRM protected or restricted and can't be downloaded."), "GEO": (200, "Not available in the server's country."),
 "GONE": (200, "The video was removed or the link is wrong."), "TIMEOUT": (200, "The download took too long."), "TOO_BIG": (200, "File is larger than the server limit."),
 "INTERRUPTED": (200, "Server restarted during this job. Retry it."), "FAILED": (200, "Download failed."), "BAD_FILE": (200, "Downloaded file was empty or invalid."),
}

def log(ev, **k):
    k.update(ts=int(time.time()), ev=ev); sys.stderr.write(json.dumps(k) + "\n"); sys.stderr.flush()
def safe_url_log(u):
    p = urllib.parse.urlparse(u); return (p.hostname or "") + p.path[:60]

# ---------- token / auth
def current_token():
    if TOKEN_FILE and os.path.exists(TOKEN_FILE): return open(TOKEN_FILE).read().strip()
    return os.environ.get("TOKEN", "")

# ---------- url safety
def public_ip(h):
    try:
        for a in socket.getaddrinfo(h, None):
            ip = ipaddress.ip_address(a[4][0].split("%")[0])
            if ip.is_private or ip.is_loopback or ip.is_link_local or ip.is_reserved or ip.is_multicast or ip.is_unspecified: return False
        return True
    except Exception: return False
def check_url(u):
    if len(u) > 2048: return "TOO_LARGE"
    p = urllib.parse.urlparse(u)
    if p.scheme not in ("http", "https") or not p.hostname: return "BAD_URL"
    h = p.hostname.lower()
    if not any(h == a or h.endswith("." + a) for a in ALLOW): return "UNSUPPORTED_SITE"
    if not public_ip(h): return "BLOCKED_HOST"
    return None
TRACK = {"igshid","igsh","si","fbclid","feature","gclid","ref","ref_src","is_from_webapp","sender_device","share_link_id","mibextid","_r","_t","share_app_id"}
def normalize(u):
    p = urllib.parse.urlsplit(u.strip()); q = [(k, v) for k, v in urllib.parse.parse_qsl(p.query) if not k.lower().startswith("utm_") and k.lower() not in TRACK]
    host = re.sub(r"^(www\.|m\.|mobile\.)", "", (p.hostname or "").lower()); host = {"twitter.com": "x.com"}.get(host, host)
    return urllib.parse.urlunsplit(("https", host, p.path.rstrip("/"), urllib.parse.urlencode(q), ""))
def site_of(u):
    h = (urllib.parse.urlparse(u).hostname or "").lower()
    for a, n in (("youtu", "youtube"), ("instagram", "instagram"), ("tiktok", "tiktok"), ("vimeo", "vimeo"), ("reddit", "reddit"), ("redd.it", "reddit"), ("twitter", "x"), ("x.com", "x"), ("facebook", "facebook"), ("fb.", "facebook"), ("t.me", "telegram")):
        if a in h: return n
    return "other"

class Redirect(urllib.request.HTTPRedirectHandler):
    max_redirections = 3
    def redirect_request(self, req, fp, code, msg, headers, newurl):
        p = urllib.parse.urlparse(newurl)
        if p.scheme not in ("http", "https") or not p.hostname or not public_ip(p.hostname): raise urllib.error.URLError("redirect to blocked host")
        return super().redirect_request(req, fp, code, msg, headers, newurl)
OPENER = urllib.request.build_opener(Redirect)
def _req(url, headers=None):
    p = urllib.parse.urlparse(url)
    if p.scheme not in ("http", "https") or not p.hostname or not public_ip(p.hostname): raise Exception("blocked host")
    return urllib.request.Request(url, headers={**BROWSER_UA, **(headers or {})})
def get(url, headers=None, timeout=30):
    with OPENER.open(_req(url, headers), timeout=timeout) as r: return r.read(5 * 1048576)
def save(url, dst, headers=None):
    n = 0
    with OPENER.open(_req(url, headers), timeout=60) as r, open(dst, "wb") as o:
        while (c := r.read(65536)):
            n += len(c)
            if n > MAXB: raise Exception("TOO_BIG")
            o.write(c)

# ---------- db
DB = sqlite3.connect(os.path.join(OUT, "jobs.db"), check_same_thread=False); DBL = threading.Lock()
DB.execute("create table if not exists jobs(id text primary key, norm text, url text, q text, state text, progress int, route text, error text, code text, file text, name text, title text, sub text, created real, client text)")
DB.execute("update jobs set state='error', code='INTERRUPTED', error=? where state in ('queued','running')", (ERR["INTERRUPTED"][1],)); DB.commit()
COLS = ["id","norm","url","q","state","progress","route","error","code","file","name","title","sub","created","client"]
def jget(jid):
    with DBL:
        r = DB.execute("select * from jobs where id=?", (jid,)).fetchone()
    return dict(zip(COLS, r)) if r else None
def jset(jid, **k):
    with DBL:
        DB.execute("update jobs set " + ",".join(f"{a}=?" for a in k) + " where id=?", (*k.values(), jid)); DB.commit()
def jnew(jid, norm, url, q, client):
    with DBL:
        DB.execute("insert into jobs(id,norm,url,q,state,progress,created,client) values(?,?,?,?,'queued',0,?,?)", (jid, norm, url, q, time.time(), client)); DB.commit()

def disk_used():
    t = 0
    for r, _, fs in os.walk(OUT):
        for f in fs:
            try: t += os.path.getsize(os.path.join(r, f))
            except OSError: pass
    return t
def cleanup(force_old=False):
    now = time.time(); lim = 0 if force_old else TTL
    with DBL: rows = DB.execute("select id from jobs where state in ('done','error') and ? - created > ?", (now, lim)).fetchall()
    for (jid,) in rows:
        shutil.rmtree(os.path.join(OUT, jid), ignore_errors=True)
        with DBL: DB.execute("delete from jobs where id=?", (jid,)); DB.commit()
    for d in os.listdir(OUT):  # partial dirs with no job row
        p = os.path.join(OUT, d)
        if os.path.isdir(p) and not jget(d) and now - os.path.getmtime(p) > 600: shutil.rmtree(p, ignore_errors=True)

# ---------- rate limit / quotas
RL = {}; RLL = threading.Lock(); DAYC = {}
def rate_ok(client, kind, limit):
    now = time.time()
    with RLL:
        k = (client, kind); l = [t for t in RL.get(k, []) if now - t < 60]
        if len(l) >= limit: RL[k] = l; return False
        l.append(now); RL[k] = l; return True
def daily_ok(client):
    day = time.strftime("%Y%m%d")
    with RLL:
        k = (client, day); DAYC[k] = DAYC.get(k, 0) + 1
        for old in [x for x in DAYC if x[1] != day]: DAYC.pop(old, None)
        return DAYC[k] <= DAILY

# ---------- error mapping
def classify(text, site):
    t = (text or "").lower()
    if "confirm you" in t and "bot" in t or ("youtube" in t and "sign in" in t) or (site == "youtube" and "login" in t): return "YT_BLOCKED"
    if site == "reddit" and ("403" in t or "blocked" in t or "login" in t or "forbidden" in t): return "REDDIT_BLOCKED"
    if "drm" in t or (site == "vimeo" and "format is not available" in t): return "DRM"
    if "login" in t or "private" in t or "sign in" in t or "cookies" in t or "credentials" in t or "authentication" in t or "401" in t: return "LOGIN_REQUIRED"
    if "geo" in t or "not available in your country" in t: return "GEO"
    if "404" in t or "not found" in t or "unavailable" in t or "removed" in t or "no video" in t: return "GONE"
    if "too_big" in t or "larger than max-filesize" in t or "file is larger" in t: return "TOO_BIG"
    if "timeout" in t or "timed out" in t: return "TIMEOUT"
    return "FAILED"
TRANSIENT = ("timed out", "timeout", "connection", "temporarily", "502", "503", "504", "reset by peer")

# ---------- downloading
def run_tool(cmd, timeout, jid=None):
    p = subprocess.Popen(cmd, stdout=subprocess.PIPE, stderr=subprocess.STDOUT, text=True)
    killer = threading.Timer(timeout, p.kill); killer.start(); last = []
    for l in p.stdout:
        last.append(l.strip())
        m = re.search(r"(\d+(?:\.\d+)?)%", l)
        if m and jid: jset(jid, progress=min(99, int(float(m.group(1)))))
    p.wait(); killer.cancel()
    return p.returncode, "\n".join(last[-4:])
def ig_direct(url):
    m = re.search(r"instagram\.com/(?:[\w.]+/)?(reel|reels|p|tv)/([\w-]+)", url)
    if not m: return None
    kind = "reel" if m.group(1) == "reels" else m.group(1)
    html = get(f"https://www.instagram.com/{kind}/{m.group(2)}/embed/captioned/").decode("utf-8", "ignore")
    v = re.search(r'video_url\\":\\"(.*?)\\"', html)
    if not v: return None
    return v.group(1).replace("\\\\\\/", "/").replace("\\\\/", "/").replace("\\/", "/").replace("\\u0026", "&").replace("\\\\u0026", "&")
def tikwm(url):
    for _ in range(3):
        r = json.loads(get("https://www.tikwm.com/api/?url=" + urllib.parse.quote(url)))
        if r.get("code") == 0: return r["data"]["play"]
        time.sleep(2)
    return None
def fmt_for(q, fmt):
    if fmt: return fmt
    if q == "audio": return "bestaudio/best"
    h = QUALITY.get(q, 1080); return f"bv*[height<={h}]+ba/b[height<={h}]/b"
def ytdlp(jid, d, url, q, fmt="", extra=()):
    cmd = ["yt-dlp", "--no-playlist", "--newline", "--socket-timeout", "30", "--max-filesize", str(MAXB), "--user-agent", UA_STR if False else BROWSER_UA["User-Agent"],
           "-f", fmt_for(q, fmt), "--merge-output-format", "mp4", "--print-to-file", "%(title)s", d + "/title.txt", "-o", d + "/src.%(ext)s", *(["--limit-rate", RATE] if RATE else []), *extra, url]
    rc, last = run_tool(cmd, 600, jid)
    src = next((os.path.join(d, f) for f in sorted(os.listdir(d)) if f.startswith("src.") and not f.endswith(".part")), None)
    return (src if rc == 0 else None), last
def fetch(jid, d, url, q, fmt):
    site = site_of(url); err = ""
    if site == "instagram":
        try:
            u = ig_direct(url)
            if u: save(u, d + "/src.mp4"); return d + "/src.mp4", "instagram-embed", ""
            err = "login required (private or not embeddable)"
        except Exception as e: err = "instagram-embed: %s" % e
    m = re.search(r"vimeo\.com/(?:.*/)?(\d{6,})", url.lower())
    if m:
        src, last = ytdlp(jid, d, "https://player.vimeo.com/video/" + m.group(1), q, fmt, ("--referer", "https://vimeo.com/", "--check-formats"))
        if src: return src, "vimeo-player", ""
        vimeo_err = last
        if "drm" in last.lower(): return None, "", last
    src, last = ytdlp(jid, d, url, q, fmt)
    if src: return src, "yt-dlp", ""
    err = last or err
    if site == "tiktok":
        try:
            u = tikwm(url)
            if u: save(u, d + "/src.mp4"); return d + "/src.mp4", "tikwm-fallback", ""
            err = "tikwm fallback returned nothing; " + err
        except Exception as e: err = "tikwm: %s; %s" % (e, err)
    return None, "", err
def sane(name):
    name = re.sub(r"[\x00-\x1f/\\:*?\"<>|]", "", name or "").strip(". ")
    return (name[:80] or "video")
def valid_media(path):
    if not os.path.exists(path) or os.path.getsize(path) < 1000: return False
    if shutil.which("ffprobe"):
        r = subprocess.run(["ffprobe", "-v", "error", "-show_entries", "format=duration", "-of", "csv=p=0", path], capture_output=True, text=True, timeout=30)
        return r.returncode == 0 and r.stdout.strip() not in ("", "N/A")
    with open(path, "rb") as f: return f.read(12)[4:8] == b"ftyp"
def run(jid, url, q, fmt, afmt, sublang):
    t0 = time.time(); d = os.path.join(OUT, jid); os.makedirs(d, exist_ok=True)
    if not os.path.realpath(d).startswith(OUT + os.sep): return jset(jid, state="error", code="BAD_PARAM", error="bad path")
    jset(jid, state="running"); site = site_of(url); err = ""
    try:
        src = route = None
        for attempt in range(3):
            src, route, err = fetch(jid, d, url, q, fmt)
            if src or not any(x in err.lower() for x in TRANSIENT): break
            time.sleep(2 ** (attempt + 1))
        if not src: raise RuntimeError(err[-300:] or "download failed")
        title = ""
        try: title = open(d + "/title.txt").read()
        except Exception: pass
        if q == "audio":
            ext = "mp3" if afmt == "mp3" else "m4a"; tmp = d + "/out.tmp." + ext
            codec = ["-c:a", "libmp3lame", "-b:a", "128k"] if ext == "mp3" else ["-c:a", "aac", "-b:a", "128k"]
            cmd = ["ffmpeg", "-y", "-loglevel", "error", "-i", src, "-vn", *codec, tmp]
        else:
            ext = "mp4"; tmp = d + "/out.tmp.mp4"; h = min(QUALITY.get(q, 720), 720)
            cmd = ["ffmpeg", "-y", "-loglevel", "error", "-i", src, "-vf", f"scale=-2:'min({h},ih)'", "-c:v", "libx264", "-preset", "veryfast", "-crf", "27", "-c:a", "aac", "-b:a", "96k", "-movflags", "+faststart", tmp]
        rc, o = run_tool(cmd, 600)
        if rc != 0: raise RuntimeError("ffmpeg failed " + o[-100:])
        if not valid_media(tmp): raise RuntimeError("BAD_FILE")
        final = os.path.join(d, "out." + ext); os.replace(tmp, final)   # atomic
        sub = ""
        if sublang and re.fullmatch(r"[A-Za-z\-,]{2,20}", sublang):
            run_tool(["yt-dlp", "--skip-download", "--write-subs", "--write-auto-subs", "--sub-langs", sublang, "--convert-subs", "srt", "-o", d + "/sub", url], 120)
            sub = next((os.path.join(d, f) for f in os.listdir(d) if f.endswith(".srt")), "")
        jset(jid, state="done", progress=100, route=route, file=final, name=sane(title or site) + "." + ext, sub=sub)
        log("job_done", id=jid, route=route, secs=round(time.time() - t0, 1), site=site)
    except Exception as e:
        msg = str(e); code = "BAD_FILE" if "BAD_FILE" in msg else classify(msg, site)
        for f in os.listdir(d):  # partial cleanup
            if ".tmp." in f or f.endswith(".part"): 
                try: os.remove(os.path.join(d, f))
                except OSError: pass
        jset(jid, state="error", code=code, error=ERR[code][1])
        log("job_fail", id=jid, code=code, secs=round(time.time() - t0, 1), site=site, host=safe_url_log(url))

JQ = queue.Queue(maxsize=20)
def worker():
    while True:
        job = JQ.get()
        try: run(*job)
        except Exception as e:
            try: jset(job[0], state="error", code="FAILED", error=ERR["FAILED"][1])
            except Exception: pass
        JQ.task_done()
def janitor():
    while True:
        time.sleep(300)
        try: cleanup()
        except Exception as e: log("cleanup_error", err=str(e)[:100])

# ---------- info (formats, thumbnail, playlist) with short cache
INFO = {}; INFOL = threading.Lock(); INFO_TTL = 600
def info(url):
    k = normalize(url); now = time.time()
    with INFOL:
        c = INFO.get(k)
        if c and now - c[0] < INFO_TTL: return c[1]
    vm = re.search(r"vimeo\.com/(?:.*/)?(\d{6,})", url.lower())
    if vm: url = "https://player.vimeo.com/video/" + vm.group(1)
    r = subprocess.run(["yt-dlp", "-J", "--flat-playlist", *(["--referer", "https://vimeo.com/"] if vm else []), "--playlist-end", str(PL_MAX), "--socket-timeout", "20", url], capture_output=True, text=True, timeout=90)
    if r.returncode != 0: raise RuntimeError((r.stderr or "")[-300:])
    j = json.loads(r.stdout); out = {}
    if j.get("_type") == "playlist":
        ents = [e for e in (j.get("entries") or []) if e][:PL_MAX]
        out = {"playlist": True, "title": j.get("title"), "count": len(ents), "limit": PL_MAX, "items": [{"i": i + 1, "title": e.get("title"), "url": e.get("url") or e.get("webpage_url")} for i, e in enumerate(ents)]}
    else:
        fm = []
        for f in j.get("formats") or []:
            if f.get("vcodec") in (None, "none") and f.get("acodec") in (None, "none"): continue
            fm.append({"id": f.get("format_id"), "ext": f.get("ext"), "height": f.get("height"), "fps": f.get("fps"), "vcodec": f.get("vcodec"), "acodec": f.get("acodec"), "size": f.get("filesize") or f.get("filesize_approx"), "note": f.get("format_note")})
        fm.sort(key=lambda x: ((x["height"] or 0), (x["size"] or 0)))
        out = {"playlist": False, "title": j.get("title"), "uploader": j.get("uploader"), "duration": j.get("duration"), "thumbnail": j.get("thumbnail"), "formats": fm[-30:], "subtitles": sorted((j.get("subtitles") or {}).keys())[:30]}
    with INFOL: INFO[k] = (now, out)
    return out

# ---------- http
class H(BaseHTTPRequestHandler):
    server_version = "VS/4"
    def reply(self, o, code=200):
        o.setdefault("api", API); b = json.dumps(o).encode()
        self.send_response(code); self.send_header("Content-Type", "application/json"); self.send_header("Content-Length", str(len(b))); self.end_headers(); self.wfile.write(b)
    def fail(self, code, extra=""):
        st, msg = ERR[code]; self.reply({"error": msg, "code": code}, st if st != 200 else 400)
    def client(self, tok): return "t:" + tok[:8] if tok else "ip:" + self.client_address[0]
    def do_GET(self):
        if len(self.path) > 4096: return self.fail("TOO_LARGE")
        u = urllib.parse.urlparse(self.path); q = urllib.parse.parse_qs(u.query)
        path = u.path[3:] if u.path.startswith("/v1") else u.path
        if path in ("/", "/health"): return self.reply({"ok": True, "version": VERSION})
        want = current_token(); tok = (q.get("t", [""])[0] or self.headers.get("X-Token", "") or self.headers.get("Authorization", "")[7:])
        if want and not hmac.compare_digest(tok.encode(), want.encode()): return self.fail("UNAUTHORIZED")
        cl = self.client(tok)
        arg = lambda n, d="": (q.get(n) or [d])[0]
        if path == "/start":
            if not rate_ok(cl, "start", 30): return self.fail("RATE_LIMIT")
            url = arg("url")
            if not url: return self.fail("MISSING_URL")
            bad = check_url(url)
            if bad: return self.fail(bad)
            if not (shutil.which("yt-dlp") and shutil.which("ffmpeg")): return self.fail("MISSING_TOOL")
            qq = arg("q", "best"); qq = qq if qq in ("best", "720", "480", "audio") else "best"
            fmt = arg("fmt"); fmt = fmt if re.fullmatch(r"[\w+\-/\[\]<=>.,]{1,60}", fmt or "") else ""
            afmt = arg("afmt", "m4a"); afmt = afmt if afmt in ("m4a", "mp3") else "m4a"
            norm = normalize(url)
            with DBL: dup = DB.execute("select id from jobs where norm=? and q=? and state in ('queued','running','done') order by created desc limit 1", (norm, qq)).fetchone()
            if dup and not fmt: return self.reply({"id": dup[0], "dup": True})
            with DBL: active = DB.execute("select count(*) from jobs where client=? and state in ('queued','running')", (cl,)).fetchone()[0]
            if active >= PER_CLIENT: return self.fail("RATE_LIMIT")
            if not daily_ok(cl): return self.fail("RATE_LIMIT")
            if disk_used() > MAXDISK:
                cleanup(force_old=True)
                if disk_used() > MAXDISK: return self.fail("DISK_FULL")
            jid = uuid.uuid4().hex[:10]; jnew(jid, norm, url, qq, cl)
            try: JQ.put_nowait((jid, url, qq, fmt, afmt, arg("subs")))
            except queue.Full:
                with DBL: DB.execute("delete from jobs where id=?", (jid,)); DB.commit()
                return self.fail("BUSY")
            log("job_start", id=jid, site=site_of(url), host=safe_url_log(url), q=qq)
            return self.reply({"id": jid})
        if path == "/status":
            if not rate_ok(cl, "status", 240): return self.fail("RATE_LIMIT")
            j = jget(arg("id"))
            if not j: return self.fail("NOT_FOUND")
            o = {k: j[k] for k in ("state", "progress", "route", "error", "code", "name", "title") if j[k] not in (None, "")}
            o["has_sub"] = bool(j["sub"]); return self.reply(o)
        if path == "/file":
            j = jget(arg("id"))
            if not j or j["state"] != "done": return self.fail("NOT_FOUND")
            f = j["sub"] if arg("kind") == "sub" and j["sub"] else j["file"]
            if not f or not os.path.realpath(f).startswith(OUT + os.sep) or not os.path.exists(f): return self.fail("NOT_FOUND")
            name = (j["name"] or "video.mp4") if f == j["file"] else "subtitles.srt"
            ct = "audio/mp4" if f.endswith(".m4a") else "audio/mpeg" if f.endswith(".mp3") else "text/plain" if f.endswith(".srt") else "video/mp4"
            size = os.path.getsize(f); start, end, status = 0, size - 1, 200
            rh = self.headers.get("Range", "")
            if rh:
                m = re.match(r"^bytes=(\d*)-(\d*)$", rh.strip())
                if not m or (not m.group(1) and not m.group(2)):
                    self.send_response(416); self.send_header("Content-Range", "bytes */%d" % size); self.end_headers(); return
                if m.group(1):
                    start = int(m.group(1)); end = min(int(m.group(2)), size - 1) if m.group(2) else size - 1
                else:
                    start = max(0, size - int(m.group(2))); end = size - 1
                if start >= size or start > end:
                    self.send_response(416); self.send_header("Content-Range", "bytes */%d" % size); self.end_headers(); return
                status = 206
            self.send_response(status); self.send_header("Content-Type", ct); self.send_header("Accept-Ranges", "bytes")
            self.send_header("Content-Length", str(end - start + 1))
            if status == 206: self.send_header("Content-Range", "bytes %d-%d/%d" % (start, end, size))
            q = urllib.parse.quote(name)
            self.send_header("Content-Disposition", 'attachment; filename="%s"; filename*=UTF-8\'\'%s' % (re.sub(r'[^A-Za-z0-9._ -]', "_", name), q)); self.end_headers()
            with open(f, "rb") as fh:
                fh.seek(start); left = end - start + 1
                while left > 0 and (c := fh.read(min(65536, left))):
                    self.wfile.write(c); left -= len(c)
            return
        if path == "/info":
            if not rate_ok(cl, "info", 20): return self.fail("RATE_LIMIT")
            url = arg("url"); bad = check_url(url) if url else "MISSING_URL"
            if bad: return self.fail(bad)
            try: return self.reply(info(url))
            except Exception as e:
                code = classify(str(e), site_of(url)); st, msg = ERR[code]; return self.reply({"error": msg, "code": code}, 200)
        if path == "/diag":
            v = lambda c: (subprocess.run(c, capture_output=True, text=True, timeout=10).stdout.splitlines() or [""])[0]
            return self.reply({"version": VERSION, "uptime": int(time.time() - START), "yt_dlp": v(["yt-dlp", "--version"]) if shutil.which("yt-dlp") else None,
                               "ffmpeg": v(["ffmpeg", "-version"])[:40] if shutil.which("ffmpeg") else None, "disk_used": disk_used(), "disk_max": MAXDISK, "queue": JQ.qsize(), "info_cache": len(INFO), "limits": {"maxmb": MAXB >> 20, "ttl": TTL, "daily": DAILY, "per_client": PER_CLIENT}})
        if path == "/cache/clear":
            with INFOL: INFO.clear()
            return self.reply({"cleared": True})
        if path == "/admin/rotate":
            if not TOKEN_FILE: return self.fail("BAD_PARAM")
            new = secrets.token_urlsafe(24); open(TOKEN_FILE, "w").write(new); os.chmod(TOKEN_FILE, 0o600); return self.reply({"token": new})
        return self.fail("NOT_FOUND")
    def log_message(self, *a): pass

def main():
    for t in ("yt-dlp", "ffmpeg"):
        if not shutil.which(t): log("missing_tool", tool=t, hint="install it, e.g. pip install yt-dlp / apt install ffmpeg")
    if HOST not in ("127.0.0.1", "localhost") and not current_token(): log("warning", msg="exposed without TOKEN")
    for _ in range(2): threading.Thread(target=worker, daemon=True).start()
    threading.Thread(target=janitor, daemon=True).start()
    ThreadingHTTPServer((HOST, int(os.environ.get("PORT", "8080"))), H).serve_forever()
if __name__ == "__main__": main()
