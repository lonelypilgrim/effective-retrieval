package io.effective.retrieval.mcp.golden;

import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.effective.retrieval.mcp.schema.ServedSchemas;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.api.Test;

/**
 * Feature 498 US3 — {@link SchemaValidator} is itself tested: one accepted and one rejected document per
 * keyword, with the exact keyword the rejection names. A validator that accepted everything would pass
 * every golden, so the negatives are the point.
 */
class SchemaValidatorSelfTest {

    private static final ObjectMapper JSON = new ObjectMapper();

    private static JsonNode j(String s) {
        try {
            return JSON.readTree(s.replace('\'', '"'));
        } catch (Exception e) {
            throw new IllegalArgumentException(s, e);
        }
    }

    private static List<SchemaValidator.Violation> v(String schema, String doc) {
        return SchemaValidator.validate(j(schema), j(doc));
    }

    @ParameterizedTest(name = "{0}")
    @CsvSource(delimiter = '|', quoteCharacter = '`', value = {
        "type             | {'type':'string'}                                   | 'a'             | 1 | type",
        "type-union       | {'type':['string','null']}                          | null            | 1 | type",
        "properties       | {'properties':{'a':{'type':'integer'}}}             | {'a':1}         | {'a':'x'} | type",
        "required         | {'required':['a']}                                  | {'a':1}         | {'b':1} | required",
        "additionalProperties | {'properties':{'a':{}},'additionalProperties':false} | {'a':1}   | {'a':1,'b':2} | additionalProperties",
        "additionalProperties-schema | {'additionalProperties':{'type':'integer'}} | {'a':1}        | {'a':'x'} | type",
        "items            | {'items':{'type':'integer'}}                        | [1,2]           | [1,'x'] | type",
        "minItems         | {'minItems':1}                                      | [1]             | [] | minItems",
        "maxItems         | {'maxItems':1}                                      | [1]             | [1,2] | maxItems",
        "minLength        | {'minLength':2}                                     | 'ab'            | 'a' | minLength",
        "maxLength        | {'maxLength':1}                                     | 'a'             | 'ab' | maxLength",
        "minimum          | {'minimum':0}                                       | 0               | -1 | minimum",
        "maximum          | {'maximum':1}                                       | 1               | 2 | maximum",
        "pattern          | {'pattern':'^a'}                                    | 'ab'            | 'ba' | pattern",
        "enum             | {'enum':['a','b']}                                  | 'b'             | 'c' | enum",
        "const            | {'const':'a'}                                       | 'a'             | 'b' | const",
        "minProperties    | {'minProperties':1}                                 | {'a':1}         | {} | minProperties",
        "maxProperties    | {'maxProperties':1}                                 | {'a':1}         | {'a':1,'b':2} | maxProperties",
        "oneOf            | {'oneOf':[{'type':'string'},{'type':'integer'}]}    | 1               | true | oneOf",
        "anyOf            | {'anyOf':[{'type':'string'},{'type':'integer'}]}    | 'a'             | true | anyOf",
        "allOf            | {'allOf':[{'minimum':1},{'maximum':3}]}             | 2               | 4 | maximum",
        "not              | {'not':{'type':'string'}}                           | 1               | 'a' | not",
        "contains         | {'contains':{'const':2}}                            | [1,2]           | [1,3] | contains",
    })
    void eachKeywordAcceptsAndRejects(String name, String schema, String ok, String bad, String keyword) {
        assertThat(v(schema, ok)).as("%s accepts %s", name, ok).isEmpty();
        List<SchemaValidator.Violation> out = v(schema, bad);
        assertThat(out).as("%s rejects %s", name, bad).isNotEmpty();
        assertThat(out).extracting(SchemaValidator.Violation::keyword).contains(keyword);
    }

    @Test
    void typeRejectionNamesTheKeywordAndPointer() {
        assertThat(v("{'properties':{'a':{'type':'string'}}}", "{'a':1}"))
                .containsExactly(new SchemaValidator.Violation("/a", "type", "expected \"string\", got integer"));
        assertThat(v("{'type':['string','null']}", "1")).extracting(SchemaValidator.Violation::keyword)
                .containsExactly("type");
    }

    @Test
    void numberAcceptsAnyNumberButIntegerOnlyWholeOnes() {
        assertThat(v("{'type':'number'}", "1.5")).isEmpty();
        assertThat(v("{'type':'number'}", "2")).isEmpty();
        assertThat(v("{'type':'integer'}", "2")).isEmpty();
        assertThat(v("{'type':'integer'}", "2.0")).isEmpty();
        assertThat(v("{'type':'integer'}", "1.5")).extracting(SchemaValidator.Violation::keyword)
                .containsExactly("type");
        assertThat(v("{'type':'number'}", "'1'")).isNotEmpty();
    }

    @Test
    void refResolvesBothDefsAndDefinitions() {
        String defs = "{'$defs':{'n':{'type':'integer'}},'properties':{'a':{'$ref':'#/$defs/n'}}}";
        String definitions = "{'definitions':{'n':{'type':'integer'}},'properties':{'a':{'$ref':'#/definitions/n'}}}";
        for (String s : List.of(defs, definitions)) {
            assertThat(v(s, "{'a':1}")).isEmpty();
            assertThat(v(s, "{'a':'x'}")).extracting(SchemaValidator.Violation::pointer).containsExactly("/a");
        }
        assertThat(v("{'$ref':'#/$defs/missing'}", "1")).extracting(SchemaValidator.Violation::keyword)
                .containsExactly("$ref");
    }

    @Test
    void oneOfFailsWhenTwoBranchesMatch() {
        assertThat(v("{'oneOf':[{'type':'integer'},{'minimum':0}]}", "1"))
                .extracting(SchemaValidator.Violation::detail).containsExactly("2 branches match, expected exactly 1");
    }

    @Test
    void anUnknownKeywordIsAViolationNotASilentPass() {
        assertThat(v("{'if':{'type':'string'}}", "1")).extracting(SchemaValidator.Violation::keyword)
                .containsExactly("unsupported");
        assertThat(v("{'items':[{'type':'string'}]}", "[1]")).extracting(SchemaValidator.Violation::keyword)
                .containsExactly("unsupported");
    }

    @Test
    void annotationsAreIgnored() {
        assertThat(v("{'description':'d','title':'t','default':1,'examples':[1],'format':'uri','$comment':'c'}",
                "1")).isEmpty();
    }

    @Test
    void everyKeywordAServedOutputSchemaUsesIsSupportedOrAnAnnotation() {
        // The served inventory, not a hand list: a schema that adopts a new keyword reds THIS test before a
        // golden can pass unvalidated against it.
        Set<String> used = new TreeSet<>();
        ServedSchemas served = ServedSchemas.served();
        for (String tool : served.names()) {
            collect(served.outputSchema(tool), used);
        }
        assertThat(used).isNotEmpty().contains("type", "$ref", "oneOf");
        Set<String> known = new TreeSet<>(SchemaValidator.SUPPORTED);
        known.addAll(SchemaValidator.CONTAINERS);
        known.addAll(SchemaValidator.ANNOTATIONS);
        assertThat(known).containsAll(used);
    }

    private static void collect(JsonNode schema, Set<String> used) {
        if (schema == null || !schema.isObject()) {
            return;
        }
        Iterator<Map.Entry<String, JsonNode>> it = schema.fields();
        while (it.hasNext()) {
            Map.Entry<String, JsonNode> e = it.next();
            used.add(e.getKey());
            JsonNode val = e.getValue();
            switch (e.getKey()) {
                case "properties", "$defs", "definitions" -> val.forEach(sub -> collect(sub, used));
                case "items", "additionalProperties", "not", "contains" -> {
                    if (val.isArray()) {
                        val.forEach(sub -> collect(sub, used));
                    } else {
                        collect(val, used);
                    }
                }
                case "oneOf", "anyOf", "allOf" -> val.forEach(sub -> collect(sub, used));
                default -> { }
            }
        }
    }
}
