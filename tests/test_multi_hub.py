import json
import os
from pathlib import Path
import subprocess
import sys
import tempfile
import threading
import time
import unittest
from http.server import ThreadingHTTPServer

ROOT=Path(__file__).resolve().parents[1]
sys.path.insert(0,str(ROOT/"server"))
sys.path.insert(0,str(ROOT/"client"))
from hub import Hub,Handler
from multi_hub import profile_path,profiles

@unittest.skipIf(os.name=="nt","HTTP test harness runs on Linux")
class MultiHubIntegration(unittest.TestCase):
    def test_two_independent_live_hubs(self):
        with tempfile.TemporaryDirectory() as tmp:
            root=Path(tmp);primary=root/"local"/"agent.json"
            servers=[];hubs=[];users=[];threads=[];proc=None
            env={**os.environ,"ASC_TEST_MODE":"1","PYTHONUNBUFFERED":"1"}
            bridge=[sys.executable,str(ROOT/"client/bridge.py")]
            def cli(args,code=None):
                e=dict(env)
                if code:e["ASC_HUB_PAIRING_CODE"]=code
                return subprocess.run(bridge+args,env=e,check=True,capture_output=True,text=True,timeout=25)
            def until(fn,timeout=15):
                end=time.monotonic()+timeout
                while time.monotonic()<end:
                    if fn():return
                    time.sleep(.2)
                self.fail("Timed out waiting for agent")
            try:
                for n in range(2):
                    srv=ThreadingHTTPServer(("127.0.0.1",0),Handler)
                    srv.daemon_threads=True
                    base="http://127.0.0.1:"+str(srv.server_port)
                    h=Hub(base_url=base,data_dir=str(root/("hub"+str(n))),test_mode=True);srv.hub=h
                    u=h.register_user("owner@example.test","ExamplePassword-12345")
                    t=threading.Thread(target=srv.serve_forever,daemon=True);t.start()
                    servers.append(srv);hubs.append(h);users.append(u);threads.append(t)
                cli(["enroll","--hub",hubs[0].base,"--config",str(primary),"--roots",str(root)],hubs[0].pairing_create(users[0]["id"]))
                original=primary.read_bytes()
                proc=subprocess.Popen(bridge+["run","--config",str(primary)],env=env,stdout=subprocess.DEVNULL,stderr=subprocess.DEVNULL)
                until(lambda:hubs[0].list_devices(users[0]["id"])[0]["online"])
                cli(["hub","add","--hub",hubs[1].base,"--config",str(primary),"--roots",str(root),"--yes"],hubs[1].pairing_create(users[1]["id"]))
                until(lambda:hubs[1].list_devices(users[1]["id"])[0]["online"])
                self.assertEqual(primary.read_bytes(),original)
                ids=[h.list_devices(u["id"])[0]["id"] for h,u in zip(hubs,users)]
                self.assertNotEqual(ids[0],ids[1])
                for h,u,did in zip(hubs,users,ids):
                    response=h.forward(u["id"],"machine_info",{"device":did})
                    self.assertFalse(response["isError"])
                second=profile_path(primary,hubs[1].base)
                self.assertTrue(second.exists())
                self.assertNotEqual((primary.parent/"device-key.secret").read_bytes(),(second.parent/"device-key.secret").read_bytes())
                cli(["hub","remove","--hub",hubs[0].base,"--config",str(primary),"--yes"])
                until(lambda:not hubs[0].list_devices(users[0]["id"]))
                self.assertFalse(hubs[1].forward(users[1]["id"],"machine_info",{"device":ids[1]})["isError"])
                self.assertIsNone(proc.poll())
                self.assertFalse((primary.parent/"device-key.secret").exists())
                cli(["hub","remove","--hub",hubs[1].base,"--config",str(primary),"--yes"])
                until(lambda:not hubs[1].list_devices(users[1]["id"]))
            finally:
                if proc:
                    proc.terminate()
                    try:proc.wait(timeout=15)
                    except subprocess.TimeoutExpired:proc.kill();proc.wait()
                for srv in servers:srv.shutdown();srv.server_close()
