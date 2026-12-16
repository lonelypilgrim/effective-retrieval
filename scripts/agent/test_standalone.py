"""Portable contract checks. Pass --smoke and a built distribution JAR for live checks."""
import json
from pathlib import Path
import subprocess
import sys
import tempfile
import unittest
from unittest.mock import Mock

HERE = Path(__file__).resolve().parent
PYTHON = [sys.executable, "-B", "-E", "-s", "-S"]


class StandaloneTest(unittest.TestCase):
    def test_imports_are_local_and_do_not_change_sys_path(self):
        program = """import sys
from pathlib import Path
root = Path(sys.argv[1])
sys.path.insert(0, str(root))
before = sys.path.copy()
import compact, lookup, agent_rows, agent_transport
assert before == sys.path
assert Path(agent_rows.__file__).parent == root == Path(agent_transport.__file__).parent
assert compact.ERService is lookup.Backend
"""
        with tempfile.TemporaryDirectory() as cwd:
            subprocess.run(PYTHON+["-c",program,str(HERE)],cwd=cwd,check=True,timeout=20)

    def test_file_mode_without_java(self):
        with tempfile.TemporaryDirectory() as name:
            root=Path(name).resolve()
            (root/"Model.java").write_text("class Model {}")
            result=subprocess.check_output(PYTHON+[str(HERE/"lookup.py"),"--root",str(root),
                "--jar","unused","Model.java"],cwd=root,timeout=20)
            self.assertEqual(json.loads(result)["rows"],[{"path":"Model.java"}])
            self.assertFalse((root/".effective-retrieval").exists())

    def test_grouped_order_defaults_and_coordinates(self):
        from agent_rows import flatten_grouped, merge_flat_row
        page=dict(artifactDefaults=dict(kind="method",coordinateSource="source"),files=[
            dict(path="B",artifacts=[dict(id="b",rank=2,lines=[8,9])]),
            dict(path="A",artifacts=[dict(id="a",rank=1,lines=[3,5])])])
        rows=flatten_grouped(page)
        self.assertEqual([r[0]["id"] for r in rows],["a","b"])
        self.assertEqual(rows[0][0]["location"],dict(path="A",startLine=3,endLine=5,coordinateSource="source"))
        self.assertEqual(merge_flat_row(dict(location=dict(rangePrecision="exact")),
            dict(location=dict(path="B")))["location"],dict(path="B",rangePrecision="exact"))
        page["files"][1]["artifacts"][0]["rank"]=2
        with self.assertRaises(ValueError):
            flatten_grouped(page)

    def test_search_envelope_and_error(self):
        from agent_transport import ERService
        api=ERService(jar="local.jar")
        api._rpc=Mock(return_value=dict(content=[dict(type="text",text='{"files":[]}')]))
        data,_,wire=api.search("x",max_results=10,cursor="next",subject_anchor=None,group_by="file")
        self.assertEqual(data,json.loads(wire))
        self.assertEqual(api._rpc.call_args.args[1],dict(name="search_artifacts",arguments=dict(
            query="x",cursor="next",maxResults=10,maxResponseSize=65536,groupBy="file",
            detailLevel="standard",deliveryPolicy="direct")))
        api._rpc.return_value=dict(isError=True,content=[dict(type="text",text="{}")])
        with self.assertRaises(ValueError):
            api.call_tool("search_artifacts",{})

    def test_timeout_kills_child_and_restart_uses_fresh_pipe(self):
        from agent_transport import ERService
        api=ERService(jar="unused")
        child="""import json, sys
for line in sys.stdin:
    msg=json.loads(line)
    if msg.get('method') in ('initialize','ping'):
        print(json.dumps(dict(id=msg['id'],result={})),flush=True)
"""
        api.jvm_argv=lambda: PYTHON+["-c",child]
        self.addCleanup(api.stop)
        api.start()
        proc=api.proc
        with self.assertRaises(TimeoutError):
            api._rpc("stall",{},timeout=.1)
        self.assertIsNotNone(proc.poll())
        self.assertIsNone(api.proc)
        api.start()
        self.assertEqual(api._rpc("ping",{},timeout=5),{})


class LiveTest(unittest.TestCase):
    """Opt in with --smoke JAR. No project files are read outside a fresh fixture."""
    @unittest.skipUnless("--smoke" in sys.argv, "requires --smoke JAR")
    def test_standalone_jar(self):
        jar = str(Path(sys.argv[-1]).resolve(strict=True))
        with tempfile.TemporaryDirectory() as directory:
            root = Path(directory).resolve()
            path = "src/main/java/demo/Notebook.java"
            source = root / path
            source.parent.mkdir(parents=True)
            source.write_text("package demo;\npublic class Notebook {\n"
                              "    public void closeBook() {}\n    public void finish() {\n"
                              "        closeBook();\n    }\n}\n")

            def run(cmd, messages=()):
                result = subprocess.run(cmd, text=True, cwd=root, timeout=120, capture_output=True,
                                        input="".join(json.dumps(m)+"\n" for m in messages), check=True)
                return result.stdout

            run(["java","-Xmx2g","-jar",jar,"index",str(root)])
            args = ["--root",str(root),"--jar",jar]
            cmd = PYTHON + [str(HERE/"lookup.py"),*args]
            single = json.loads(run(cmd+["Notebook"]))
            self.assertEqual(single["rows"][0]["path"],path)
            self.assertIn(path,run(PYTHON+[str(HERE/"compact.py"),*args,"Notebook"]))
            requests = [dict(name="er_project",arguments={}),
                        dict(name="er_lookup",arguments=dict(query="Notebook")),
                        dict(name="find_callers",arguments=dict(name="closeBook",owner="Notebook")),
                        dict(name="find_usages",arguments=dict(name="closeBook"))]
            batch = [json.loads(line) for line in run(cmd+["--batch"],requests).splitlines()]
            self.assertEqual(batch[0]["freshness"],"FRESH")
            self.assertEqual(single,batch[1])
            self.assertEqual(batch[2]["status"],"verified")
            site, = batch[2]["sites"]
            self.assertEqual((site["path"],site["line"]),(path,5))
            self.assertEqual(batch[3]["groups"][0]["kind"],"verified")
            messages = [dict(jsonrpc="2.0",id=1,method="initialize",params=dict(
                            protocolVersion="2024-11-05",capabilities={},clientInfo=dict(name="check",version="1"))),
                        dict(jsonrpc="2.0",method="notifications/initialized",params={}),
                        dict(jsonrpc="2.0",id=2,method="tools/list",params={})]
            messages.extend(dict(jsonrpc="2.0",id=i,method="tools/call",params=r)
                            for i,r in enumerate(requests,3))
            frames = [json.loads(line) for line in run(cmd+["--mcp"],messages).splitlines()]
            self.assertEqual([f["id"] for f in frames],list(range(1,7)))
            self.assertEqual([t["name"] for t in frames[1]["result"]["tools"]],
                             ["er_lookup","find_callers","find_usages","er_project"])
            for reply,expected in zip(frames[2:],batch,strict=True):
                self.assertFalse(reply["result"]["isError"])
                self.assertEqual(json.loads(reply["result"]["content"][0]["text"]),expected)

            selected = requests[1:3]
            small = cmd+["--minimal-tools"]
            mini = [json.loads(line) for line in run(small+["--batch"],selected).splitlines()]
            self.assertEqual(mini,batch[1:3])
            wire = run(small+["--mcp","--task-guide"],messages[:3]+messages[4:6])
            replies = [json.loads(line)["result"] for line in wire.splitlines()]
            self.assertEqual([t["name"] for t in replies[1]["tools"]],["er_lookup","find_callers"])
            self.assertIn("find_callers",replies[0]["instructions"])
            self.assertEqual([json.loads(r["content"][0]["text"]) for r in replies[2:]],mini)


if __name__=="__main__":
    if len(sys.argv)==3 and sys.argv[1]=="--smoke":
        unittest.main(argv=[sys.argv[0],"LiveTest"])
    else:
        unittest.main()
