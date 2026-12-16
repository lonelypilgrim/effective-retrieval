"""Regression guards for opt-in service paths."""
import unittest

import flow_graph as fg
import service_flows as sf
from lookup import Session, Lookup
from lookup_service import encode
import test_callers as fixtures

ROUTE=dict(route="/flow",verb="GET")


class ServiceTest(unittest.TestCase):
    def test_parameter_resolution_in_default_and_overload(self):
        first="package a;\nimport orders.Order;\npublic interface Port { default void use(Order o) {} }"
        second="package b;\nimport billing.Order;\npublic class Impl implements Port { public void use(Order o) {} }"
        self.assertEqual(fg.resolve(first,"Order"),"orders.Order")
        self.assertNotEqual(fg.resolve(first,"Order"),fg.resolve(second,"Order"))
        self.assertIsNone(fg.resolve(first,"List<Order>"))
        self.assertIsNone(fg.resolve("package a;\nimport foreign.*;\nclass A {}","Order"))
        self.assertEqual(fg.resolve("package a; import static b.F.sort; class C {}","Long"),"java.lang.Long")
        self.assertIsNone(fg.resolve("package a; import b . Long; class C {}","Long"))
        self.assertEqual(fg.resolve(first,"int"),"int")
        self.assertEqual(fg.resolve(second,"Long"),"java.lang.Long")

    def test_field_receiver(self):
        self.assertEqual(fg.receiver(["void save() {"," store.save(value);","}"],"store",1),"save")
        for bad in [["void save(Store store) {"," store.save(value);","}"],
                    ["void f() { Store store=null;"," store.save(value);","}"],
                    ["void f() {"," other.store.save(value);","}"],
                    ["void f() {"," store.save(value); second.save(value);","}"],
                    ["void f() {"," list.forEach(store -> store.save(value));","}"]]:
            self.assertIsNone(fg.receiver(bad,"store",1))

    def test_no_heuristic_overload_or_grouped_call(self):
        iface="java.interface:p.Store"
        fields=dict(targetPrecision="declaring-class-fallback",resolutionStrategy="declaring-class-fallback",
                    invocationForm="direct",callKind="method",targetResolution="may",candidateIds=[],candidateCount=0)
        info=dict(targetId=iface,confidence="HEURISTIC",fields=fields,evidence=[dict(lineStart=2)])
        self.assertTrue(fg.type_hint(info,iface))
        self.assertFalse(fg.type_hint(info,"java.interface:q.Store"))
        for change in [dict(candidateCount=1),dict(candidateIds=["x"]),dict(invocationForm="reference"),
                       dict(targetPrecision="exact-member")]:
            self.assertFalse(fg.type_hint(dict(info,fields=dict(fields,**change)),iface))
        for order in [(2,4),(4,2)]:
            self.assertFalse(fg.type_hint(dict(info,evidence=[dict(lineStart=n) for n in order]),iface))

    def test_explicit_table(self):
        lines=["@Entity",'@Table(name = "users")',"public class User {}"]
        self.assertEqual(fg.table_line(lines,1,3,"USERS"),2)
        self.assertIsNone(fg.table_line(lines,1,3,"AUDIT"))
        for bad in ['// @Table(name = "users")','@Table(name = "users" + SUFFIX)',
                    '@Table(name = SOME_FIELD)', '@Other(label="users")']:
            self.assertIsNone(fg.table_line([lines[0],bad,lines[-1]],1,3,"USERS"))

    def test_clipped_or_ambiguous_anchor(self):
        c=dict(kind="spring.endpoint",matchedString="/flow",httpMethods=["GET"],artifactId="spring.endpoint:p.Web#run()",
               handler=dict(artifactId="java.method:p.Web#run()",producer="spring-beans",
                            confidence="EXACT",linkType="spring.endpoint.handled_by"))
        data=dict(freshnessState="CURRENT",pageInfo=dict(hasMore=False),truncated=False,candidates=[c])
        self.assertEqual(sf.anchor(data,ROUTE),c)
        for bad in [dict(pageInfo=dict(hasMore=True)),dict(truncated=True),dict(candidates=[c,c]),
                    dict(candidates=[dict(c,httpMethods=["POST"])]),dict(candidates=[])]:
            self.assertIsNone(sf.anchor(dict(data,**bad),ROUTE))

    def test_tool_disabled_and_input_bounded(self):
        fx=fixtures.CallerTest()
        fx.setUp()
        self.addCleanup(fx.doCleanups)
        engine=Lookup(str(fx.root),fx.backend)
        s=Session(engine)
        self.addCleanup(s.selection.close)
        self.assertNotIn(sf.TOOL["name"],s.services)
        s=Session(engine,service_flows=True)
        self.addCleanup(s.selection.close)
        for bad in [dict(brief=False),dict(detailFor="f"*64),dict(route="a"),dict(route="/x?y"),
                    dict(route="/"+"a"*1024),dict(verb="OTHER"),dict(verb=[])]:
            r=s.batch(dict(name=sf.TOOL["name"],arguments=dict(ROUTE,**bad)))
            self.assertEqual(r["code"],"invalid_request")
        fx.backend.bind.assert_not_called()

    def test_no_promotion_after_size_cut(self):
        row=dict(dispatch="unknown",paths=[dict(operation="a"*18000)])
        reply=sf.bounded(dict(candidates=[row]*3,limits=[],dispatch="unknown",execution="unknown"))
        self.assertEqual(reply["candidates"],[row])
        self.assertEqual(reply["dispatch"],"unknown")
        self.assertIn("bytes",reply["limits"])
        self.assertLessEqual(len(encode(reply).encode()),32768)

    def test_conflicting_method_target_blocks_type_observation(self):
        graph=object.__new__(fg.Graph)
        graph.generation="g"
        fields=dict(targetPrecision="declaring-class-fallback",resolutionStrategy="declaring-class-fallback",
                    invocationForm="direct",callKind="method",targetResolution="may",candidateIds=[],candidateCount=0)
        item=dict(sourcePath="A.java",lineStart=7,lineEnd=7,confidence="HEURISTIC",
                  producer="java-source",precision="EXACT_RANGE")
        hint=dict(targetId="java.interface:p.Store",confidence="HEURISTIC",fields=fields,evidence=[item],
                  producer="java-source",generationId="g")
        impl=dict(id="java.method:p.A#run()",path="A.java")
        field=dict(type=hint["targetId"])
        graph.edges=lambda *_:[hint]
        op=graph.operation(impl,field,"save",7)
        self.assertEqual(op["methodResolution"],"unresolved")
        self.assertNotIn("target",op)
        other=dict(hint,targetId="java.method:q.Store#save()")
        graph.edges=lambda *_:[hint,other]
        self.assertIsNone(graph.operation(impl,field,"save",7))

    def test_interface_overload_in_another_package_is_not_an_override(self):
        graph=object.__new__(fg.Graph)
        contract="java.method:p.Port#use(Order)"
        impl="java.method:p.Impl#use(Order)"
        handler="java.method:p.Web#post(Order)"
        graph.masked={
            "Port.java":["package p;","import a.Order;","public interface Port {",
                         " default void use(Order arg) {}","}"],
            "Impl.java":["package p;","import b.Order;","public class Impl implements Port {",
                         " public void use(Order arg) {}","}"]}
        graph.nodes={contract:dict(fields=dict(containingType="p.Port",parameterTypes=["Order"])),
                     "java.interface:p.Port":{},
                     impl:dict(fields=dict(containingType="p.Impl",parameterTypes=["Order"],modifiers=["public"]))}
        graph.methods={contract,impl}
        def member(key):
            return dict(id=key,name="use",start=4,end=4,line=4,path="Port.java" if key==contract else "Impl.java")
        graph.member=member
        graph.declared=lambda *_:True
        graph.direct=lambda *_:[dict(caller=handler,callee=contract)]
        graph.witness=lambda *_:4
        graph.edges=lambda key,*_:([dict(targetId=contract)] if key==handler else [dict(sourceId=impl,id="edge")])
        limits=set()
        self.assertEqual(list(sf.candidates(graph,dict(id=handler),limits)),[])
        self.assertIn("unverified_override",limits)
        for path,package in (("Port.java","a"),("Impl.java","b")):
            graph.masked[path][:2]=["package p; import "+package+".Order;",""]
        self.assertEqual(list(sf.candidates(graph,dict(id=handler),set())),[])
        graph.masked["Impl.java"][0]="package p; import a.Order;"
        candidate,=sf.candidates(graph,dict(id=handler),set())
        self.assertEqual(candidate["override"]["source"],impl)
        self.assertEqual(candidate["override"]["target"],contract)
        self.assertEqual(candidate["dispatch"],"unknown")

    def test_generic_owner_and_missing_package_types_are_unsafe(self):
        graph=object.__new__(fg.Graph)
        graph.masked={"Port.java":["package p; interface Port<T> { default void use(T value) {} }"]}
        graph.nodes={"api":dict(fields=dict(parameterTypes=["T"])),"java.class:p.T":{}}
        member=dict(id="api",path="Port.java")
        self.assertIsNone(graph.params(member))
        graph.masked["Port.java"]=["package p; interface Port { default void use(T value) {} }"]
        self.assertEqual(graph.params(member),["p.T"])
        del graph.nodes["java.class:p.T"]
        self.assertIsNone(graph.params(member))
        graph.nodes.update({"java.class:p.T":{},"java.interface:p.T":{}})
        self.assertIsNone(graph.params(member))

    def test_clipped_anchor_discloses_why(self):
        graph=type("Graph",(),dict(generation="g"))
        reply=sf.walk(graph,dict(truncated=True,pageInfo=dict(hasMore=True)),ROUTE)
        self.assertEqual(reply["status"],"no_anchor")
        self.assertEqual(reply["limits"],["anchor_window"])

    def test_shadowed_parameter_and_multiline_receiver_are_unsafe(self):
        self.assertIsNone(fg.receiver(["void f() { other.","  store.save(1);","}"],"store",1))
        self.assertIsNone(fg.receiver(["void f() {"," other.store.save(1);","}"],"store",1))
        self.assertIsNone(fg.receiver(["void f() {"," store.save(1); store.save(2);","}"],"store",1))
        self.assertIsNone(fg.receiver(["void f() {"," store .save(1);","}"],"store",1))

class EvidencePaths(unittest.TestCase):
    def test_scope_and_limits(self):
        path="app/src/main/java/p/A.java"
        def observe(text):
            from caller_evidence import strip_noise
            return fg.wiring(strip_noise(text).splitlines(),path,"A")
        body='public class A {\n @Profile("test")\n void f() {}\n}'
        marks=observe('package p;\r\n// @Primary 雪\r\n@Profile("secret")\r\n@org.springframework.context.annotation.Primary\r\n'+body)
        self.assertEqual(marks["status"],"observed")
        self.assertEqual([(m["name"],m["line"],m["path"]) for m in marks["markers"]],
                         [("Profile",3,path),("Primary",4,path)])
        self.assertNotIn("secret",encode(marks))
        self.assertEqual(observe(body)["markers"],[])
        for source in ['@Profile("x")\npackage p;\n'+body,'@Other(\n@Primary\n)\n'+body,
                       'public @Primary class A {}','@Profile("profile") '+body,'class B {}',
                       '@Profile("x")\npublic class A']:
            self.assertEqual(observe(source),dict(status="unsupported_prefix",markers=[]))
        clipped=observe('@Primary\n'*9+body)
        self.assertEqual(clipped["status"],"truncated")
        self.assertEqual([m["line"] for m in clipped["markers"]],list(range(1,9)))

    def test_body_rejects_sibling_invocations(self):
        def isolated(text):
            lines=text.splitlines()
            return fg.isolated_body(lines,dict(start=1,end=len(lines),name="run",line=1))
        self.assertTrue(isolated("public void run() { if(ok) { store.save(); } }"))
        for text in ["public void run() {} void other() { store.delete(); }",
                     "public void run() {\n} void other() { store.delete();\n}",
                     "void before(){ store.save(); } public void run() {}",
                     "public void run() {", "public void run() { store.delete(); } extra()",
                     "public void run() { Object x = new X() {void f(){store.delete();}}; }"]:
            self.assertFalse(isolated(text),text)

    def test_module_layout(self):
        for path,want in [("src/main/java/A.java","."),("p/q/src/main/java/A.java","p/q"),
                          ("x/src/main/java/p/src/main/java/A.java",None),
                          ("src/main/java/src/main/java/A.java",None),("a/src/main/java2/A.java",None),
                          ("a/MyClass.java",None)]:
            row=dict(path=path,line=1)
            sf.annotate([dict(inner=row)])
            self.assertEqual(row["modulePath"],want)

    def test_request_false_and_malformed(self):
        req=sf.ServiceFlows(None,None)
        req.run=lambda args:args
        self.assertEqual(req.call(dict(ROUTE,evidencePaths=False)),ROUTE)
        self.assertEqual(req.call(dict(ROUTE,evidencePaths=True)),dict(ROUTE,evidencePaths=True))
        reversed_args=dict(verb="GET",route="/flow")
        for args in [reversed_args,dict(reversed_args,evidencePaths=False)]:
            self.assertEqual(encode(req.call(args)),encode(reversed_args))
        for invalid in [0,1,None,[],"false"]:
            self.assertEqual(req.call(dict(ROUTE,evidencePaths=invalid))["code"],"invalid_request")

    def test_stops_and_caps(self):
        class Trace:
            def receivers(self,impl):
                for i in range(1,37):
                    yield dict(id="field",type=str(i)), "load", i
            def operation(self,impl,field,name,line):
                if line>18:
                    return None
                return dict(kind="stored_call",target="m",line=line)
            def mappings(self,key):
                if key!="18":
                    yield dict(table=key)
            def member(self,key):
                return dict(id=key,path="Store.java",line=1)
        for repeat in range(2):
            candidate=dict(implementation=dict(id="one",path="App.java"),paths=[],stops=[])
            used=dict(paths=0,stops=0)
            limits=set()
            sf.collect(Trace(),candidate,limits,used)
            self.assertEqual([p["operation"]["line"] for p in candidate["paths"]],list(range(1,17)))
            self.assertEqual([s["line"] for s in candidate["stops"]],list(range(18,34)))
            self.assertEqual(candidate["stops"][0]["reason"],"missing_mapping")
            self.assertEqual(candidate["stops"][1]["reason"],"unverified_operation")
            self.assertTrue({"paths","stops"}<=limits)
            for stop in candidate["stops"]:
                self.assertFalse({"target","declaration","table","proof"} & stop.keys())
            for p in candidate["paths"]:
                self.assertEqual(p["operation"]["declaration"]["id"],"m")

    def test_full_stop_list_does_not_suppress_later_mappings(self):
        class Trace:
            def receivers(self,impl):
                for line in range(1,19):
                    yield dict(id="f",type="store" if line==18 else "other"),"lookup",line
            def operation(self,impl,field,name,line):
                return dict(kind="source_observation",line=line)
            def mappings(self,key):
                if key=="store":
                    yield dict(table="orders")
        item=dict(implementation=dict(path="P.java"),paths=[],stops=[])
        limits=set()
        sf.collect(Trace(),item,limits,dict(paths=0,stops=0))
        self.assertEqual(limits,{"stops"})
        self.assertEqual(len(item["stops"]),16)
        self.assertEqual(item["paths"][0]["operation"]["line"],18)

    def test_no_missing_reason_for_an_entirely_clipped_branch(self):
        class Trace:
            def receivers(self,impl):
                yield dict(id="field",type="store"),"query",7
            def operation(self,*args):
                return dict(kind="source_observation")
            def mappings(self,key):
                yield dict(table=key)
        item=dict(implementation=dict(path="P.java"),paths=[],stops=[])
        limits=set()
        sf.collect(Trace(),item,limits,dict(paths=16,stops=0))
        self.assertEqual(limits,{"paths"})
        self.assertEqual(item["stops"],[])

    def test_method_evidence_outside_source(self):
        graph=object.__new__(fg.Graph)
        graph.methods={"java.method:p.A#f()":dict(generationId="artifacts-1",producer="java-source",
            qualifiedName="p.A#f()",name="f",sourceLocation="A.java",
            evidence=[dict(sourcePath="A.java",producer="java-source",lineStart=1,lineEnd=2)])}
        graph.source=lambda *_:["void f() {}"]
        with self.assertRaises(ValueError):
            graph.member("java.method:p.A#f()")
