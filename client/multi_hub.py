"""Local per-hub enrollment and worker supervisor. No shared device tokens."""
from __future__ import annotations

import argparse
import hashlib
import json
import os
from pathlib import Path
import platform
import signal
import subprocess
import sys
import time
from urllib.parse import urlsplit
from urllib.error import HTTPError

def origin(value):
    from bridge import check_url
    value=value.strip().rstrip("/")
    if "://" not in value:value="https://"+value
    check_url(value)
    p=urlsplit(value)
    if not p.hostname or p.password or p.username:raise ValueError("Invalid hub address")
    host=p.hostname.lower()
    if ":" in host:host="["+host+"]"
    port=p.port
    if port and not (p.scheme=="https" and port==443):host+=":"+str(port)
    return p.scheme+"://"+host

def profiles(primary, include_paused=True):
    primary=Path(primary)
    candidates=[primary]
    directory=primary.parent/"hubs"
    if directory.is_dir() and not directory.is_symlink():
        candidates += sorted(p/"agent.json" for p in directory.iterdir() if p.is_dir() and not p.is_symlink())
    result=[]
    for p in candidates:
        if not p.is_file() or p.is_symlink():continue
        try:
            conf=json.loads(p.read_text(encoding="utf-8-sig"))
            if not isinstance(conf,dict):continue
            hub=origin(conf["hub_url"])
            paused=p.with_name("paused").exists()
            if not include_paused and paused:continue
            result.append((p,hub,conf,paused))
        except (ValueError,OSError,KeyError,TypeError):continue
    return result

def profile_path(primary, hub):
    base=primary.parent/"hubs"
    if base.is_symlink():raise RuntimeError("Unsafe profile directory")
    out=base/hashlib.sha256(hub.encode()).hexdigest()[:24]/"agent.json"
    if out.parent.is_symlink() or out.is_symlink():raise RuntimeError("Unsafe profile path")
    return out

def find(primary, hub):
    for item in profiles(primary):
        if item[1]==hub and not item[2].get("removed"):return item
    return None

def atomic_text(p,text):
    from bridge import secure_write
    import tempfile
    p.parent.mkdir(parents=True,exist_ok=True)
    fd,name=tempfile.mkstemp(prefix=".asc-",dir=p.parent);os.close(fd)
    t=Path(name)
    try:secure_write(t,text);os.replace(t,p)
    finally:t.unlink(missing_ok=True)

def verified_token(p,conf):
    from bridge import decrypt_secret
    key=Path(conf["token_file"])
    if key.parent.resolve()!=p.parent.resolve() or key.name not in ("device-key.secret","device-key.dpapi") or key.is_symlink():
        raise RuntimeError("Unexpected credential path")
    value=key.read_text(encoding="utf-8").strip()
    return key,decrypt_secret(value) if os.name=="nt" else value

def revoke(p,conf):
    from bridge import request
    key,token=verified_token(p,conf)
    did=conf["device_id"]
    try:
        result=request(origin(conf["hub_url"]),"/agent/unpair",{"confirm_device_id":did},token,did,timeout=12)
        if result.get("revoked") is not True:raise RuntimeError("Hub did not confirm revocation")
    except HTTPError as e:
        if e.code!=401:raise
    return key

def remove(primary,p,conf):
    # Stop only this profile. Retain its config until revocation is confirmed.
    marker=p.with_name("paused")
    marker.touch(mode=0o600,exist_ok=True)
    key=revoke(p,conf)
    if p==primary:
        # Keep the legacy path readable by the tray/service, without a token.
        # A new local enrollment can replace the primary tombstone.
        copy=dict(conf);copy.pop("token_file",None);copy["removed"]=True
        atomic_text(p,json.dumps(copy,ensure_ascii=False,indent=2))
    else:p.unlink()
    key.unlink(missing_ok=True)

def command(args):
    from bridge import enroll,default_config,exclusive_agent_lock
    primary=Path(args.config).expanduser().resolve()
    if args.operation=="list":
        for _,hub,c,paused in profiles(primary):
            if not c.get("removed"):print(hub,"|",c.get("name",""),"|","Отключён" if paused else "Включён")
        return
    hub=origin(args.hub or input("HTTPS-адрес хаба: "))
    # Serialize local profile edits, but never lock the polling workers.
    with exclusive_agent_lock(primary.parent/"profile-management"/"agent.json"):
        entry=find(primary,hub)
        if args.operation=="add":
            if entry and not entry[2].get("removed"):
                print("Хаб уже добавлен:",hub);return
            if len([x for x in profiles(primary) if not x[2].get("removed")])>=16:raise RuntimeError("Лимит: 16 хабов")
            if args.interactive:
                mode=input("Доступ [1: чтение / 2: полный]: ").strip()
                if mode not in ("","1","2"):raise ValueError("Неверный режим")
                args.full=mode=="2"
                paths=input("Каталоги через ; [домашний каталог]: ").strip()
                args.roots=[x.strip() for x in paths.split(";") if x.strip()] if paths else [str(Path.home())]
            if args.full and not args.roots:raise ValueError("Для полного доступа укажите --roots")
            if not args.yes:
                print("Хаб:",hub,"; доступ:", "полный" if args.full else "только чтение")
                print("Каталоги:", "; ".join(args.roots or [str(Path.home())]))
                if input("Подключить? [y/N]: ").strip().lower() not in ("y","yes","д","да"):return
            # Preserve the original profile. Additional hubs always have their own keys.
            p=profile_path(primary,hub)
            if p.exists():raise RuntimeError("Profile already exists; use hub list")
            en=argparse.Namespace(hub=hub,name=args.name or platform.node(),roots=args.roots or [str(Path.home())],write=args.full,exec=args.full,gui=args.full and os.name=="nt",delete=False,config=str(p))
            enroll(en)
            p.with_name("paused").unlink(missing_ok=True)
            print("Хаб добавлен. Работающий агент подключит его автоматически.")
        else:
            if not entry or entry[2].get("removed"):raise RuntimeError("Хаб не найден")
            p,_,conf,_=entry
            if args.operation=="pause":
                p.with_name("paused").touch(mode=0o600,exist_ok=True)
            elif args.operation=="resume":
                verified_token(p,conf)
                p.with_name("paused").unlink(missing_ok=True)
                os.utime(p,None)
            elif args.operation=="remove":
                if not args.yes and input("Отвязать "+hub+"? [y/N]: ").strip().lower() not in ("y","yes","д","да"):return
                remove(primary,p,conf)
            print("Готово:",hub)

def configure_parser(sub,default):
    cmd=sub.add_parser("hub",help="Manage local hub profiles")
    cmd.add_argument("operation",choices=["list","add","pause","resume","remove"])
    cmd.add_argument("--hub")
    cmd.add_argument("--config",default=str(default))
    cmd.add_argument("--name")
    cmd.add_argument("--roots",nargs="+")
    cmd.add_argument("--full",action="store_true")
    cmd.add_argument("--yes",action="store_true")
    cmd.add_argument("--interactive",action="store_true")

def tray_status(primary,entries,workers,failed):
    if os.name!="nt":return
    logs=Path(os.environ.get("LOCALAPPDATA",str(Path.home())))/"ASC-Remote-Hub"/"logs"
    now=time.time()
    rows=[]
    for p,hub,c,paused in profiles(primary):
        if c.get("removed"):continue
        active=p in workers and workers[p][0].poll() is None
        online=False
        if active:
            try:
                marker=(logs if p==primary else p.parent)/"agent.ready.json"
                m=json.loads(marker.read_text(encoding="utf-8"))
                online=m["device_id"]==c["device_id"] and -2<=now-float(m["connected_at"])<=45
            except (OSError,ValueError,KeyError,TypeError):pass
        state="paused" if paused else "online" if online else "offline"
        rows.append({"hub":hub,"state":state})
    atomic_text(logs/"hubs.status.json",json.dumps({"updated_at":now,"hubs":rows},ensure_ascii=False))

def supervise(args):
    from bridge import exclusive_agent_lock
    primary=Path(args.config).expanduser().resolve()
    workers={}; failed={}; stopping=False
    def stop(*_):
        nonlocal stopping
        stopping=True
    for sig in (signal.SIGINT,signal.SIGTERM):
        signal.signal(sig,stop)
    def finish(proc):
        if proc.poll() is None:
            proc.terminate()
            try:proc.wait(timeout=5)
            except subprocess.TimeoutExpired:proc.kill();proc.wait(timeout=3)
    with exclusive_agent_lock(primary.parent/"supervisor"/"agent.json"):
        try:
            while not stopping:
                entries={}
                for p,hub,c,_ in profiles(primary,False):
                    if c.get("removed"):continue
                    try:entries[p]=(hub,c,p.stat().st_mtime_ns)
                    except FileNotFoundError:continue
                for p,(proc,stamp) in list(workers.items()):
                    if p not in entries or entries[p][2]!=stamp:
                        finish(proc);workers.pop(p);failed.pop(p,None)
                    elif proc.poll() is not None:
                        # A clean exit (e.g. revoked token) is not retried until local profile changes.
                        failed[p]=(stamp,time.monotonic()+5 if proc.returncode else float("inf"))
                        workers.pop(p)
                for p in list(failed):
                    if p not in entries:failed.pop(p,None)
                for p,(hub,c,stamp) in entries.items():
                    if p in workers:continue
                    if p in failed and failed[p][0]==stamp and time.monotonic()<failed[p][1]:continue
                    command=[sys.executable,str(Path(__file__).with_name("bridge.py")),"run-single","--config",str(p),"--shared-lock",str(primary.parent/"shared-jobs"/"agent.json")]
                    if p!=primary:command+=["--marker-dir",str(p.parent)]
                    workers[p]=(subprocess.Popen(command),stamp)
                try:tray_status(primary,entries,workers,failed)
                except (OSError,ValueError):pass
                time.sleep(2)
        finally:
            for proc,_ in workers.values():finish(proc)
