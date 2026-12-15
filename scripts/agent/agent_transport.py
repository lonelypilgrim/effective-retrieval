"""Single-session stdio client for a trusted local ER distribution."""
import json
import os
import queue
import subprocess
import threading
import time


class ERService:
    """One caller at a time. A stopped or timed-out server can be started again."""

    def __init__(self, *, jar=None, heap="2g", fast_start=False, native_callers=False):
        self.native_callers = native_callers
        # A child may restart after a refusal or its regular bind limit. Keep only
        # the last accepted publication identity and hashes across restarts.
        self.evidence_pin = None
        self.jar = jar
        self.heap = heap
        self.fast_start = fast_start
        self.proc = None
        self._id = 0
        self._binds = 0

    def jvm_argv(self):
        flags = ["-XX:TieredStopAtLevel=1"] if self.fast_start else []
        initial = "128m" if self.fast_start else self.heap
        return ["java", *flags, "--enable-native-access=ALL-UNNAMED",
                f"-Xms{initial}", f"-Xmx{self.heap}", "-XX:+UseG1GC", "-XX:MaxGCPauseMillis=200",
                "-Dfile.encoding=UTF-8", "-cp", self.jar,
                "io.effective.retrieval.mcp." + ("CompanionServer" if self.native_callers else "McpServerMain")]

    @staticmethod
    def _read(stream, replies):
        # Each process owns its queue. A delayed EOF cannot reach a later process.
        try:
            with stream:
                for line in stream:
                    if line.strip():
                        replies.put(line)
        except OSError:
            pass
        finally:
            replies.put(None)

    def start(self):
        if self.proc is not None:
            return
        if not self.jar:
            raise ValueError("Supply the ER distribution JAR")
        self._replies = queue.SimpleQueue()
        self._binds = 0
        self.proc = subprocess.Popen(self.jvm_argv(), stdin=subprocess.PIPE, stdout=subprocess.PIPE,
                                     stderr=subprocess.DEVNULL, env=dict(os.environ, ER_MCP_TOOL_TIER="advanced"))
        self._reader = threading.Thread(target=self._read, args=(self.proc.stdout, self._replies), daemon=True)
        try:
            self._reader.start()
            self._rpc("initialize", dict(protocolVersion="2024-11-05", capabilities={},
                                         clientInfo=dict(name="er-companion", version="1")))
            self._send("notifications/initialized", {})
        except BaseException:
            self.stop(force=True)
            raise

    def stop(self, *, force=False):
        proc = self.proc
        if proc is None:
            return
        self.proc = None
        if force and proc.poll() is None:
            proc.kill()
        try:
            proc.stdin.close()
        except OSError:
            pass
        try:
            proc.wait(timeout=20)
        except subprocess.TimeoutExpired:
            proc.kill()
            proc.wait(timeout=10)
        if self._reader.ident is None:
            proc.stdout.close()
        else:
            self._reader.join(timeout=.5)

    def _send(self, method, params, **fields):
        frame = dict(jsonrpc="2.0", method=method, params=params, **fields)
        self.proc.stdin.write(json.dumps(frame, allow_nan=False).encode() + b"\n")
        self.proc.stdin.flush()

    def _rpc(self, method, params, timeout=600):
        self._id += 1
        self._send(method, params, id=self._id)
        deadline = time.monotonic() + timeout
        while True:
            remaining = deadline - time.monotonic()
            try:
                if remaining <= 0:
                    raise queue.Empty
                line = self._replies.get(timeout=remaining)
            except queue.Empty:
                self.stop(force=True)
                raise TimeoutError("ER response timed out") from None
            if line is None:
                raise RuntimeError("ER closed the response stream")
            reply = json.loads(line)
            if not isinstance(reply, dict):
                raise ValueError("Invalid ER response")
            if type(reply.get("id")) is not int or reply["id"] != self._id:
                continue
            if "error" in reply or "result" not in reply:
                raise RuntimeError("ER request failed")
            return reply["result"]

    def call_tool(self, name, arguments, timeout=600):
        start = time.monotonic()
        reply = self._rpc("tools/call", dict(name=name, arguments=arguments), timeout=timeout)
        if not isinstance(reply, dict) or reply.get("isError", False) is not False:
            raise ValueError("ER tool failed")
        blocks = reply.get("content")
        if not (isinstance(blocks, list) and len(blocks) == 1 and isinstance(blocks[0], dict)
                and blocks[0].get("type") == "text" and isinstance(blocks[0].get("text"), str)):
            raise ValueError("Expected one text response")
        raw = blocks[0]["text"]
        data = json.loads(raw)
        if not isinstance(data, dict) or "error" in data:
            raise ValueError("Invalid tool payload")
        return data, (time.monotonic() - start) * 1000, raw

    def bind(self, project_root):
        if self.proc is None or self.proc.poll() is not None or self._binds >= 40:
            self.stop()
            self.start()
        data, elapsed, _ = self.call_tool("manage_project_index",
                                          dict(action="bind", projectRoot=os.path.abspath(project_root)), timeout=900)
        self._binds += 1
        return data, elapsed

    def search(self, query, *, max_results, group_by, cursor=None, subject_anchor=None):
        args = dict(query=query, maxResults=max_results, maxResponseSize=65536,
                    detailLevel="standard", deliveryPolicy="direct", groupBy=group_by)
        if cursor:
            args["cursor"] = cursor
        if subject_anchor is not None:
            args["subjectAnchor"] = subject_anchor
        return self.call_tool("search_artifacts", args)
