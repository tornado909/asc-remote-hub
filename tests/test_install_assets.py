"""Public installer endpoints and domain portability."""
import hashlib
from html.parser import HTMLParser
import io
from http.server import ThreadingHTTPServer
from pathlib import Path
import socket
import sys
import tarfile
import tempfile
import threading
import unittest
from urllib.request import urlopen

HERE=Path(__file__).resolve().parents[1]
sys.path.insert(0,str(HERE/"server"))
from hub import Hub,Handler
from distribution import CLI,AGENT,RELEASE,ALLOWED_FILES,build_distributions

class Tags(HTMLParser):
    def __init__(self):
        super().__init__()
        self.ids=set()
        self.duplicates=set()
    def handle_starttag(self,tag,attrs):
        fields=dict(attrs)
        if "id" in fields:
            if fields["id"] in self.ids:self.duplicates.add(fields["id"])
            self.ids.add(fields["id"])

class InstallerAssetTests(unittest.TestCase):
    @classmethod
    def setUpClass(cls):
        cls.tmp=tempfile.TemporaryDirectory()
        sock=socket.socket()
        sock.bind(("127.0.0.1",0))
        port=sock.getsockname()[1]
        sock.close()
        cls.hub=Hub(base_url=f"http://127.0.0.1:{port}",data_dir=cls.tmp.name,test_mode=True)
        cls.server=ThreadingHTTPServer(("127.0.0.1",port),Handler)
        cls.server.hub=cls.hub
        cls.server.daemon_threads=True
        cls.thread=threading.Thread(target=cls.server.serve_forever,daemon=True)
        cls.thread.start()
        cls.url=f"http://127.0.0.1:{port}"
    @classmethod
    def tearDownClass(cls):
        cls.server.shutdown()
        cls.server.server_close()
        cls.thread.join(4)
        cls.tmp.cleanup()

    def test_binary_urls_match_generated_assets(self):
        for uri,name in (("/cli.tgz",CLI),("/"+CLI,CLI),("/downloads/"+AGENT,AGENT)):
            expected=self.hub.public_packages[name].read_bytes()
            with urlopen(self.url+uri,timeout=8) as response:
                self.assertEqual(response.status,200)
                self.assertEqual(response.headers.get("Content-Type"),"application/gzip")
                self.assertEqual(response.read(),expected)
            self.assertGreater(len(expected),2000)

    def test_public_site_contains_login_not_private_dashboard(self):
        with urlopen(self.url+"/",timeout=8) as response:
            page=response.read().decode("utf8")
            self.assertEqual(response.headers.get("Cache-Control"),"no-store")
            self.assertEqual(response.headers.get("Vary"),"Cookie")
        tags=Tags()
        tags.feed(page)
        self.assertFalse(tags.duplicates)
        for id in ("auth-form","auth-email","auth-password","tab-login","tab-register"):
            self.assertIn(id,tags.ids)
        for id in ("panel","errors-section","errors-header-count","devices","admin-panel",
                   "quick-installer","install-command","install-copy","install-win",
                   "install-linux","install-deps-command","install-deps-copy",
                   "install-bootstrap-script","install-bootstrap-run-hint","manage-agent"):
            self.assertNotIn(id,tags.ids)
        self.assertNotIn(AGENT,page)
        self.assertNotIn("/downloads/",page)
        self.assertNotIn("private-deployment.example.invalid",page)
        self.assertNotIn("tornado909",page)
        self.assertIn('src="/static/auth.js"',page)
        self.assertNotIn('src="/static/dashboard.js"',page)
        with urlopen(self.url+"/static/common.js",timeout=8) as response:
            js=response.read().decode("utf8")
        self.assertIn("location.origin+" + chr(39) + "/cli.tgz" + chr(39), js)
        self.assertIn("copyInstallValue",js)
        self.assertIn("DEPENDENCY_COMMANDS",js)
        self.assertIn("install-deps-copy",js)
        self.assertIn("bootstrap.ps1",js)
        self.assertIn("bootstrap.sh",js)
        self.assertNotIn("private-deployment.example.invalid",js)

    def test_latest_cli_alias_reports_current_release_and_bundles_game_agent(self):
        import json
        self.assertEqual(CLI,"cli-"+RELEASE+".tgz")
        with urlopen(self.url+"/cli.tgz",timeout=8) as response:
            latest=response.read()
        with urlopen(self.url+"/"+CLI,timeout=8) as response:
            explicit=response.read()
        self.assertEqual(latest,explicit)
        with tarfile.open(fileobj=io.BytesIO(latest),mode="r:gz") as tar:
            info=json.loads(tar.extractfile("package/package.json").read())
            cli=tar.extractfile("package/bin/connect.cjs").read().decode("utf8")
            self.assertEqual(info["version"],RELEASE)
            self.assertIn("const VERSION='"+RELEASE+"';",cli)
            self.assertIn("const ARCHIVE='"+AGENT+"';",cli)
            bundled=tar.extractfile("package/assets/"+AGENT).read()
        with tarfile.open(fileobj=io.BytesIO(bundled),mode="r:gz") as tar:
            files=tar.getnames()
            self.assertIn("asc-remote-hub/client/asc_game_agent.py",files)
            self.assertIn("asc-remote-hub/install/game_agent_settings.py",files)
            self.assertFalse(any(x.lower().endswith((".exe",".dll",".onnx")) for x in files))

    def test_same_release_multiple_domains_produce_distinct_clis(self):
        with tempfile.TemporaryDirectory() as a,tempfile.TemporaryDirectory() as b:
            aa=build_distributions(HERE,Path(a),"https://hub-one.example.net")
            bb=build_distributions(HERE,Path(b),"https://another.example.org:8443")
            self.assertEqual(aa[AGENT].read_bytes(),bb[AGENT].read_bytes())
            self.assertNotEqual(aa[CLI].read_bytes(),bb[CLI].read_bytes())
            for origin,content in (("https://hub-one.example.net",aa[CLI].read_bytes()),
                                   ("https://another.example.org:8443",bb[CLI].read_bytes())):
                with tarfile.open(fileobj=io.BytesIO(content),mode="r:gz") as tar:
                    code=tar.extractfile("package/bin/connect.cjs").read().decode("utf8")
                    self.assertIn(origin,code)
                    self.assertNotIn("private-deployment.example.invalid",code)
                    self.assertNotIn("__HUB_ORIGIN__",code)
                    self.assertNotIn("__ARCHIVE_SHA256__",code)
            with tarfile.open(aa[AGENT],mode="r:gz") as tar:
                names=tar.getnames()
                self.assertTrue(all(x.startswith("asc-remote-hub/") for x in names))
                self.assertFalse(any(".env" in x or "sqlite" in x or "backup" in x for x in names))
                self.assertEqual(len(names),len(ALLOWED_FILES)+1)
                self.assertIn("asc-remote-hub/install/asc-remote-hub.ico",names)
                icon=tar.extractfile("asc-remote-hub/install/asc-remote-hub.ico").read()
                self.assertEqual(icon[:4],bytes((0,0,1,0)))
                self.assertGreater(len(icon),4000)

    def test_distribution_normalizes_windows_checkout_shell_scripts(self):
        import json
        import shutil
        import subprocess
        with tempfile.TemporaryDirectory() as tmp:
            root=Path(tmp)/"source"
            for rel in (*ALLOWED_FILES,"server/installer_cli/connect.cjs"):
                dst=root/rel
                dst.parent.mkdir(parents=True,exist_ok=True)
                raw=(HERE/rel).read_bytes()
                if rel.endswith(".sh") or rel=="install/remote-hub":
                    raw=raw.replace(b"\r\n",b"\n").replace(b"\n",b"\r\n")
                    self.assertIn(b"\r\n",raw)
                dst.write_bytes(raw)
            packages=build_distributions(root,Path(tmp)/"output","https://hub.example.org")
            agent=packages[AGENT].read_bytes()
            with tarfile.open(fileobj=io.BytesIO(agent)) as archive:
                for rel in ALLOWED_FILES:
                    raw=archive.extractfile("asc-remote-hub/"+rel).read()
                    if rel.endswith(".sh") or rel=="install/remote-hub":
                        expected=(HERE/rel).read_bytes().replace(b"\r\n",b"\n")
                        self.assertEqual(raw,expected)
                        self.assertNotIn(b"\r",raw)
                        if shutil.which("bash"):
                            subprocess.run(["bash","-n"],input=raw,check=True)
                            if rel.endswith("install_linux.sh"):
                                result=subprocess.run(["bash","-s"],input=raw,capture_output=True)
                                self.assertEqual(result.returncode,2)
                                self.assertIn(b"Usage:",result.stderr)
                                self.assertNotIn(b"pipefail",result.stderr)
                    else:
                        self.assertEqual(raw,(root/rel).read_bytes())
            with tarfile.open(packages[CLI]) as archive:
                self.assertEqual(archive.extractfile("package/assets/"+AGENT).read(),agent)
                self.assertIn(hashlib.sha256(agent).hexdigest().encode(),archive.extractfile("package/bin/connect.cjs").read())

    def test_brand_icons_available_without_authentication(self):
        with urlopen(self.url+"/",timeout=8) as response:
            html=response.read().decode("utf-8")
        self.assertIn('href="/favicon.ico"',html)
        self.assertIn('src="/static/brand-mark.png"',html)
        for uri,mime,filename in (
            ("/favicon.ico","image/x-icon","favicon.ico"),
            ("/static/brand-mark.png","image/png","brand-mark.png"),
            ("/apple-touch-icon.png","image/png","brand-mark.png"),
        ):
            with urlopen(self.url+uri,timeout=8) as response:
                self.assertEqual(response.status,200)
                self.assertEqual(response.headers.get("Content-Type"),mime)
                self.assertEqual(response.read(),(HERE/"server"/"static"/filename).read_bytes())

    def test_bootstrap_routes_are_domain_specific_and_public(self):
        for uri,marker in (
            ("/bootstrap.ps1","$DependenciesOnly"),
            ("/bootstrap.sh","--deps-only")
        ):
            with urlopen(self.url+uri,timeout=8) as response:
                self.assertEqual(response.status,200)
                self.assertTrue(response.headers.get("Content-Type").startswith("text/plain"))
                self.assertEqual(response.headers.get("Cache-Control"),"no-store")
                source=response.read().decode("utf8")
            self.assertIn(self.hub.base,source)
            self.assertIn(marker,source)
            self.assertNotIn("__HUB_ORIGIN__",source)
            self.assertNotIn("private-deployment.example.invalid",source)
            self.assertNotIn("shell: true",source)
            self.assertIn("/cli.tgz",source)
        with urlopen(self.url+"/",timeout=8) as response:
            page=response.read().decode("utf8")
        self.assertNotIn('href="/bootstrap.ps1"',page)
        self.assertIn('href="/bootstrap.ps1"',(HERE/'server/static/dashboard.html').read_text(encoding='utf8'))

    def test_bootstrap_scripts_never_embed_private_hub(self):
        templates=[
            (HERE/"server/static/bootstrap.ps1").read_text("utf8"),
            (HERE/"server/static/bootstrap.sh").read_text("utf8")
        ]
        for template in templates:
            self.assertEqual(template.count("'__HUB_ORIGIN__'"),1)
            self.assertNotIn("private-deployment.example.invalid",template)
        windows,linux=templates
        self.assertIn("CheckOnly",windows)
        self.assertIn("MODE=check",linux)
        self.assertIn("Python.Python.3.12",windows)
        self.assertIn("OpenJS.NodeJS.LTS",windows)
        self.assertIn("--deps-only",linux)
        self.assertIn("--no-install-recommends",linux)
        self.assertIn('node "$cli"',linux)
        self.assertIn("--verify-cli",linux)
        self.assertNotIn("nodejs npm python3",linux)
        self.assertIn("npm/npx are not needed",linux)

    def test_health_and_oauth_still_work(self):
        for route in ("/healthz","/.well-known/oauth-authorization-server"):
            with urlopen(self.url+route,timeout=8) as response:
                self.assertEqual(response.status,200)
