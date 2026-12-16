"""Direct requests against a checked Java fixture, including artificial overload inventories."""
import unittest
from unittest.mock import patch

import lookup
from lookup_service import Lookup,encode
import test_callers as f


class Symbols(unittest.TestCase):
    def setUp(self):
        fx=self.fx=f.CallerTest()
        fx.setUp()
        self.addCleanup(fx.doCleanups)
        fx.backend.native_callers=False
        self.session=lookup.Session(Lookup(str(fx.root),fx.backend))
        self.addCleanup(self.session.selection.close)

    def symbol(self,query="Desk.reset",**args):
        return self.session.dispatch("er_lookup",dict(query=query,mode="symbol",flexible=True,**args))

    def callers(self,**args):
        return self.session.dispatch("find_callers",dict(flexible=True,**args))

    def test_spellings(self):
        for text in ("reset","reset()","Desk#reset","demo.Desk.reset()","Desk reset","demo.Desk reset()"):
            page=self.symbol(text)
            self.assertEqual(page["status"],"declaration",page)
            self.assertEqual(page["target"]["snippet"],"    void reset() {")
            self.assertEqual(page["target"]["line"],5)
            self.assertEqual(page["target"]["id"],f.TARGET)
            self.assertLessEqual(len(encode(page).encode()),1200)
        self.assertEqual(self.symbol(maxBytes=1024)["decision"],"cite_declaration")
        for text in ("Desk.reset(int)","Desk reset String","Other#reset","other.Desk reset"):
            self.assertEqual(self.symbol(text)["decision"],"abstain")

    def test_scope_and_original_filters(self):
        plain=dict(name="reset",owner="Desk",intent="callers",signature="reset()",path=f.PATH,line=5)
        base=self.session.dispatch("find_callers",plain)
        self.assertEqual(self.callers(**dict(plain,signature="()")),base)
        self.assertEqual(self.callers(name="Desk#reset()",scope="tests")["decision"],"abstain")
        self.assertEqual(self.callers(**dict(plain,line=6))["status"],"no_target")
        self.assertEqual(self.callers(**dict(plain,path="other.java"))["status"],"no_target")
        self.assertEqual(self.session.dispatch("find_callers",dict(plain,signature="()"))["repair"]["field"],"signature")

    def test_decline(self):
        with patch.object(self.fx.backend,"bind",side_effect=AssertionError):
            for text in ("", " ", "Desk  ", "Desk..reset", "a#b#c", "a#b x", "a\nb",
                         "x"*1025, "a(final int)", "a(int x)", "a(int,)", "a(void)", "a(int...) extra",
                         "a(int...,T)", "a(,int)", "a(T<>)", "a(List<T)", "a(?)", "a(T..)", "a([])",
                         "a("+"X<"*17+"T"+">"*17+")", "a(@Nullable X)", "a(T [2])"):
                self.assertEqual(self.symbol(text)["code"],"invalid_request",text)
            for args in (dict(owner="Desk"),dict(signature="()"),dict(brief=True),dict(intent="declaration"),
                         dict(maxBytes=1023),dict(limit=21),dict(selection="x"),dict(minScore=.3)):
                self.assertEqual(self.symbol(**args)["code"],"invalid_request")
            for args in (dict(name="Desk#reset",owner="Desk"),dict(name="reset()",signature="()"),
                         dict(name="reset",signature="other()"),dict(name="reset",intent="production"),
                         dict(name="reset",scope="production",intent="declaration"),dict(name="reset",line=1),
                         dict(name="reset",callers={}),dict(name="reset",callerFocus="*")):
                self.assertEqual(self.callers(**args)["code"],"invalid_request")
            for mode in ("file","description","literal","auto"):
                for flag in (True,False,1,"yes"):
                    args=dict(mode=mode,query="reset",flexible=flag)
                    self.assertEqual(self.session.dispatch("er_lookup",args)["code"],"invalid_request")
            small=lookup.Session(self.session.engine,minimal=True)
            self.addCleanup(small.selection.close)
            self.assertEqual(small.dispatch("find_callers",dict(name="reset",flexible=True))["code"],"invalid_request")

    def install(self,signatures):
        import hashlib
        fx=self.fx
        lines=["package demo;","class Desk {"]
        ids=[]
        rows=[]
        for i,signature in enumerate(signatures,3):
            name="java.method:demo.Desk#"+signature
            ids.append(name)
            lines.append("    void reset("+signature[6:-1]+(" value" if signature!="reset()" else "")+") {}")
            rows.append(f.artifact(name,i,i))
        fx.source.write_text("\n".join(lines+["}"])+"\n")
        fx.graph.update(artifacts=rows,links=[])
        fx.cache["entries"][f.PATH].update(artifactIds=ids, contentHash="sha256:"+hashlib.sha256(fx.source.read_bytes()).hexdigest())
        fx.save()
        def call(tool,args):
            if args["name"]=="reset":
                ref=[dict(f.ref(k,i,i),rank=i-2) for i,k in enumerate(ids,3)]
                return f.page(candidates=ref,omittedCount=0,truncated=False),0,""
            i=ids.index("java.method:"+args["name"])
            return f.page(unique=f.ref(ids[i],i+3,i+3)),0,""
        fx.backend.call_tool.side_effect=call

    def test_raw_requires_confirmation(self):
        self.install(["reset(Iterable<? extends O>)","reset(int)"])
        q="Desk reset Iterable"
        view=self.symbol(q)
        self.assertEqual(view["decision"],"clarify")
        selected,=view["choices"]
        self.assertEqual((selected["match"],selected["number"]),("raw_type",1))
        token=selected["selection"]
        page=self.symbol(q,selection=token)
        self.assertEqual(page["decision"],"cite_declaration",page)
        self.assertEqual(page["target"]["snippet"],selected["snippet"])
        self.assertEqual(page["target"]["signature"],"reset(Iterable<? extends O>)")
        for other in ("Desk.reset(Iterable)","Desk reset int","Desk reset Iterable<?>"):
            self.assertEqual(self.symbol(other,selection=token)["code"],"invalid_selection")
        for other in ("Desk reset Iterable<O>","Desk reset Iterable<? super O>","Desk reset java.lang.Iterable",
                      "Desk reset Iterable[]","Desk reset Iterable<String>","Desk reset()"):
            self.assertEqual(self.symbol(other)["status"],"no_target")
        self.assertEqual(self.symbol("Desk reset Iterable< ? extends O >")["status"],"declaration")
        self.fx.save("new")
        self.assertEqual(self.symbol(q,selection=token)["code"],"invalid_selection")
        token=self.symbol(q)["choices"][0]["selection"]
        self.fx.source.write_text(self.fx.source.read_text().replace("value","vxlue"))
        self.assertEqual(self.symbol(q,selection=token)["code"],"source_changed")
        self.fx.source.unlink()
        self.assertEqual(self.symbol(q)["status"],"error")

    def test_exact_types_and_arity(self):
        self.install(["reset(Map<K,List<T>>[])","reset(T...)","reset()"])
        for text in ("Desk.reset(Map<K, List<T>>[])","Desk reset T...", "reset()"):
            self.assertEqual(self.symbol(text)["status"],"declaration",text)
        for text in ("Desk.reset(Map<K,List<S>>[])","Desk reset T[]", "reset(Map)", "reset(K,List<T>)"):
            self.assertEqual(self.symbol(text)["status"],"no_target",text)
        self.assertEqual(self.symbol("reset(Map[])")["decision"],"clarify")
        self.assertEqual(self.symbol("reset")["decision"],"clarify")

    def test_pages_and_selection(self):
        self.install(["reset()","reset(int)","reset(String)"])
        first=self.symbol(limit=1)
        self.assertTrue(first["truncated"])
        second=self.symbol(limit=1,cursor=first["cursor"])
        self.assertEqual(second["choices"][0]["number"],2)
        token=second["choices"][0]["selection"]
        self.assertEqual(self.symbol(limit=1,selection=token)["target"]["signature"],"reset(int)")
        self.assertEqual(self.symbol(limit=2,selection=token)["code"],"invalid_selection")
        self.assertEqual(self.symbol("Desk#reset",limit=1,cursor=first["cursor"])["code"],"invalid_cursor")
        self.assertEqual(self.symbol(limit=1,cursor="0."+first["cursor"].split(".")[1])["code"],"invalid_cursor")
        reduced=self.symbol(maxBytes=1024)
        self.assertTrue(reduced["truncated"])
        self.assertLessEqual(len(encode(reduced).encode()),1024)
        callers=self.callers(name="Desk.reset")
        selected=callers["choices"][1]["selection"]
        self.assertEqual(self.callers(name="Desk.reset",selection=selected)["status"],"no_verified_sites")
        self.assertEqual(self.callers(name="Desk.reset",intent="callers",selection=selected)["code"],"invalid_selection")
        self.fx.save("different")
        self.assertEqual(self.symbol(limit=1,cursor=first["cursor"])["code"],"invalid_cursor")

    def test_zero_fit(self):
        self.install(["reset("+"A"*1300+")"])
        self.assertEqual(self.symbol()["code"],"increase_max_bytes")
        self.assertIn("32768",self.symbol()["next"])
        self.assertEqual(self.symbol(maxBytes=8192)["status"],"declaration")

    def test_choice_binding_and_witness_budget(self):
        import decisions
        options=[dict(id="a"),dict(id="b")]
        params=dict(intent="callers",name="reset")
        token=decisions.choose(options,params,"root",{"id":1},False)[0]["selection"]
        for rows,root,reader in [(options,"root",True),(options,"else",False),(options[::-1],"root",False)]:
            with self.assertRaises(decisions.Unavailable):
                decisions.choose(rows,dict(params,selection=token),root,{"id":1},reader)

    def test_later_oversize_does_not_hide_first_choice(self):
        self.install(["reset()","reset("+"A"*1300+")"])
        first=self.symbol()
        self.assertEqual(first["status"],"ambiguous")
        self.assertTrue(first["truncated"])
        self.assertEqual(first["choices"][0]["signature"],"reset()")
        self.assertEqual(self.symbol(cursor=first["cursor"])["code"],"increase_max_bytes")

    def test_supported_and_unsupported_lexical_forms(self):
        import symbols
        for value in ("Map<A,B>,X[]","Set<? super T>, Map<X,List<Y>>","T...","int[]","String"):
            hint=symbols.types(value)
            self.assertEqual(symbols.match({"signature":"m("+value+")"},hint),"exact")
        self.assertIsNone(symbols.match({"signature":"m(A, B)"},symbols.types("B, A")))
        self.assertIsNone(symbols.match({"signature":"m(List<T>[])"},symbols.types("List...")))
        self.assertIsNone(symbols.match({"signature":"m(List<List<T>>)"},symbols.types("List<List>")))
        with self.assertRaises(symbols.Unavailable):
            symbols.match({"signature":"m(@A int)"},symbols.types("int"))

    def test_qualified_owner_and_signature_must_both_hold(self):
        self.install(["reset(List<String>)","reset(List<Integer>)"])
        for q in ("Desk.reset(List)","demo.Desk reset List"):
            page=self.symbol(q,maxBytes=4096)
            self.assertEqual(page["decision"],"clarify")
            self.assertEqual([c["match"] for c in page["choices"]],["raw_type","raw_type"])
            self.assertEqual([c["number"] for c in page["choices"]],[1,2])
            selected=page["choices"][1]
            full=self.symbol(q,maxBytes=4096,selection=selected["selection"])
            self.assertEqual(full["target"]["id"],selected["id"])
            self.assertEqual(full["target"]["signature"],"reset(List<Integer>)")
            self.assertEqual(full["target"]["line"],4)
        for q in ("Other.reset(List)","other.Desk reset List","Desk.reset(List<T>)"):
            self.assertEqual(self.symbol(q)["decision"],"abstain")

    def test_distinct_operation_and_raw_request_bindings(self):
        self.install(["reset()","reset(int)"])
        a=self.symbol("reset",limit=1,maxBytes=4096)
        b=self.callers(name="reset",intent="declaration",limit=1,maxBytes=4096)
        self.assertNotEqual(a["cursor"],b["cursor"])
        self.assertNotEqual(a["choices"][0]["selection"],b["choices"][0]["selection"])
        self.assertEqual(self.symbol("reset",limit=1,maxBytes=4096,
                                     selection=b["choices"][0]["selection"])["code"],"invalid_selection")
        self.assertEqual(self.symbol("reset",limit=1,maxBytes=4096,cursor=b["cursor"])["code"],"invalid_cursor")
        self.assertEqual(self.symbol("reset",limit=1,maxBytes=4096,
                                     cursor=a["cursor"],selection=a["choices"][0]["selection"])["code"],
                         "invalid_cursor")

    def test_unsupported_request_types_are_rejected_before_binding(self):
        with patch.object(self.fx.backend,"bind",side_effect=AssertionError):
            for field in ("owner","signature","name","scope","intent","selection","cursor"):
                for value in (None,{},False,[],1,-1):
                    args={"name":"reset",field:value}
                    self.assertEqual(self.callers(**args)["code"],"invalid_request")
            for value in ("", "yes", False, 0, None, []):
                args=dict(name="reset",flexible=value)
                self.assertEqual(self.session.dispatch("find_callers",args)["code"],"invalid_request")
