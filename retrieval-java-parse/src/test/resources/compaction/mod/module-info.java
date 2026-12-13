/* Feature 486 census fixture (TQ-007): the module directive node kinds. */
@Deprecated
open module census.fixture {
    requires transitive java.logging;
    exports census.fixture;
    opens census.fixture.internal to java.base;
    uses java.util.spi.ToolProvider;
    provides java.util.spi.ToolProvider with census.fixture.Tool;
}
