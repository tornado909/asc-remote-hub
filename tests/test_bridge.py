import contextlib
import io
from pathlib import Path
import sys
import tempfile
import threading
import time
import unittest

sys.path.insert(0,str(Path(__file__).resolve().parents[1]/"client"))
from bridge import exclusive_agent_lock,busy_heartbeat,record_connected_marker,load_config,VERSION

class BridgeReliabilityTests(unittest.TestCase):
    def test_config_loads_utf8_with_bom_and_preserves_roots(self):
        import json
        import os
        from unittest import mock
        with tempfile.TemporaryDirectory() as temp:
            directory=Path(temp)
            config=directory/"agent.json"
            token=directory/"device-key.secret"
            token.write_text("A"*48,encoding="utf-8")
            roots=[str(directory),str(directory/"project")]
            (directory/"project").mkdir()
            config.write_text(json.dumps({
                "hub_url":"https://private-deployment.example.invalid",
                "device_id":"d_test","token_file":str(token),
                "name":"Test Device","roots":roots,
                "permissions":{"write":True,"exec":True,"gui":False,"delete":False}
            }),encoding="utf-8-sig")
            with mock.patch.dict(os.environ, {}, clear=False), mock.patch(
                    "bridge.decrypt_secret", return_value="A"*48):
                loaded,secret,agent=load_config(config)
                self.assertEqual(loaded["roots"],roots)
                self.assertEqual(secret,"A"*48)
                self.assertEqual(os.environ["ASC_RC_ROOTS"],";".join(roots))


    def test_windows_desktop_permissions_are_independent_per_hub(self):
        from bridge import desktop_profile_policy
        full={"write":True,"exec":True,"gui":True}
        restricted={"gui":True}
        read_only={"write":False,"exec":False,"gui":False}
        interactive="ASC_RC_ALLOW_INTERACTIVE_GUI"
        active="ASC_RC_UIA_ALLOW_ACTIVE_USER"
        cases=[
            (full,(True,True)),
            ({**full,"interactive_gui":False},(False,True)),
            ({**full,"uia_active_user":False},(True,False)),
            (restricted,(False,False)),
            ({**restricted,"interactive_gui":True},(True,False)),
            ({**read_only,"interactive_gui":True,"uia_active_user":True},(False,False)),
        ]
        for permissions,expected in cases:
            with self.subTest(permissions=permissions):
                policy=desktop_profile_policy(permissions,windows=True)
                self.assertEqual((policy[interactive],policy[active]),expected)
                self.assertFalse(any(desktop_profile_policy(permissions,windows=False).values()))

    def test_profile_loading_clears_inherited_desktop_permissions(self):
        import json
        import os
        from unittest import mock
        with tempfile.TemporaryDirectory() as temp:
            root=Path(temp)
            with mock.patch.dict(os.environ,{"ASC_RC_ALLOW_INTERACTIVE_GUI":"1",
                 "ASC_RC_UIA_ALLOW_ACTIVE_USER":"1"}):
                for name,permissions in (
                    ("first",{"write":True,"exec":True,"gui":True}),
                    ("second",{"gui":False,"interactive_gui":True,"uia_active_user":True}),
                ):
                    folder=root/name;folder.mkdir()
                    token=folder/"device-key.secret";token.write_text("A"*48)
                    config=folder/"agent.json"
                    config.write_text(json.dumps({"hub_url":"https://hub.example.org",
                        "token_file":str(token),"roots":[str(root)],"permissions":permissions}))
                    with mock.patch("bridge.decrypt_secret",return_value="A"*48):
                        _,_,agent=load_config(config)
                    allowed=os.name=="nt" and name=="first"
                    self.assertEqual(agent.allow_interactive_gui,allowed)
                    self.assertEqual(agent.uia_active_user_override,allowed)
                    self.assertEqual(os.environ["ASC_RC_ALLOW_INTERACTIVE_GUI"],"1" if allowed else "0")
                    self.assertEqual(agent.machine_info({})["permissions"]["interactive_gui"],allowed)
                    if name=="second":self.assertNotIn("press_keys",agent.tools)

    def test_ready_marker_contains_no_credentials_and_is_atomic(self):
        import json
        with tempfile.TemporaryDirectory() as tmp:
            folder=Path(tmp)
            self.assertTrue(record_connected_marker("device-test",directory=folder))
            data=json.loads((folder/"agent.ready.json").read_text())
            self.assertEqual(data["device_id"],"device-test")
            self.assertEqual(data["version"],VERSION)
            self.assertGreater(data["pid"],0)
            self.assertGreater(data["connected_at"],0)
            self.assertEqual(set(data),{"device_id","version","pid","connected_at"})
            self.assertTrue(record_connected_marker("device-test2",directory=folder))
            self.assertEqual(json.loads((folder/"agent.ready.json").read_text())["device_id"],"device-test2")
            self.assertEqual(len(list(folder.iterdir())),1)

    def test_exclusive_lock_blocks_duplicate_in_same_account(self):
        with tempfile.TemporaryDirectory() as temp:
            cfg=Path(temp)/"agent.json"
            with exclusive_agent_lock(cfg):
                with self.assertRaises(RuntimeError):
                    with exclusive_agent_lock(cfg):
                        self.fail("duplicate agent acquired lock")
            with exclusive_agent_lock(cfg):
                pass
            self.assertTrue((cfg.parent/"agent.lock").exists())

    def test_heartbeat_runs_only_during_busy_operation(self):
        busy=threading.Event()
        stop=threading.Event()
        revoked=threading.Event()
        seen=[]
        t=threading.Thread(target=busy_heartbeat,
              args=(busy,stop,revoked,lambda:seen.append(time.monotonic()),0.02),
              daemon=True)
        t.start()
        time.sleep(0.07)
        self.assertEqual(len(seen),0)
        busy.set()
        time.sleep(0.10)
        busy.clear()
        emitted=len(seen)
        self.assertGreaterEqual(emitted,2)
        time.sleep(0.06)
        self.assertEqual(len(seen),emitted)
        stop.set()
        t.join(2)
        self.assertFalse(t.is_alive())
        self.assertFalse(revoked.is_set())

    def test_heartbeat_rejecting_auth_stops_worker(self):
        from urllib.error import HTTPError
        busy=threading.Event()
        busy.set()
        stop=threading.Event()
        revoked=threading.Event()
        called=[]
        def sender():
            called.append(1)
            raise HTTPError("https://example.test",401,"no auth",{},None)
        with contextlib.redirect_stderr(io.StringIO()):
            t=threading.Thread(target=busy_heartbeat,
                args=(busy,stop,revoked,sender,0.015),daemon=True)
            t.start()
            t.join(1)
        self.assertTrue(revoked.is_set())
        self.assertFalse(t.is_alive())
        self.assertEqual(len(called),1)
