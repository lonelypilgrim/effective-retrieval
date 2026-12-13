package io.effective.retrieval.plugin.liquibase;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;

/**
 * Feature 106: the line locator resolves 1-based evidence lines that the Liquibase library discards. Each
 * test asserts a distinct resolution rule; a miss must fall back to a file-level line, never an invented one.
 */
class ChangelogLineLocatorTest {

    @Test
    void resolvesChangeSetLineRegardlessOfAttributeOrder() {
        // SETUP: id before author on one, author before id on another.
        String text = """
                <databaseChangeLog>
                  <changeSet id="1" author="alice"/>
                  <changeSet author="bob" id="2"/>
                </databaseChangeLog>""";
        ChangelogLineLocator locator = new ChangelogLineLocator(text);

        // ACTION + VERIFY
        assertThat(locator.changeSetLine("1", "alice")).isEqualTo(2);
        assertThat(locator.changeSetLine("2", "bob")).isEqualTo(3);
    }

    @Test
    void resolvesChangeSetLineWithSingleQuotedAttributes() {
        // SETUP: single-quoted attribute values.
        ChangelogLineLocator locator = new ChangelogLineLocator(
                "<databaseChangeLog>\n  <changeSet id='7' author='carol'/>\n</databaseChangeLog>");

        // ACTION + VERIFY
        assertThat(locator.changeSetLine("7", "carol")).isEqualTo(2);
    }

    @Test
    void unlocatableChangeSetFallsBackToLineOne() {
        // SETUP: the id/author do not appear in the text.
        ChangelogLineLocator locator = new ChangelogLineLocator("<databaseChangeLog/>");

        // ACTION + VERIFY: never invents a line.
        assertThat(locator.changeSetLine("missing", "nobody")).isEqualTo(1);
    }

    @Test
    void resolvesCreateTableLineAtOrAfterChangeSetLine() {
        // SETUP: two createTable for the same name; the locator picks the one at/after fromLine.
        String text = """
                <databaseChangeLog>
                  <changeSet id="1" author="a">
                    <createTable tableName="t"/>
                  </changeSet>
                  <changeSet id="2" author="a">
                    <createTable tableName="t"/>
                  </changeSet>
                </databaseChangeLog>""";
        ChangelogLineLocator locator = new ChangelogLineLocator(text);

        // ACTION + VERIFY: from line 5 (second changeSet) we get the second createTable on line 6.
        assertThat(locator.createTableLine("t", 5)).isEqualTo(6);
        // ...and from the top we get the first one on line 3.
        assertThat(locator.createTableLine("t", 1)).isEqualTo(3);
    }

    @Test
    void unlocatableCreateTableFallsBackToFromLine() {
        // SETUP
        ChangelogLineLocator locator = new ChangelogLineLocator("<databaseChangeLog/>");

        // ACTION + VERIFY
        assertThat(locator.createTableLine("absent", 4)).isEqualTo(4);
    }

    @Test
    void emptyChangelogTextIsHandledWithoutError() {
        // SETUP
        ChangelogLineLocator locator = new ChangelogLineLocator(null);

        // ACTION + VERIFY: null text → no match → fallback lines.
        assertThat(locator.changeSetLine("1", "a")).isEqualTo(1);
        assertThat(locator.createTableLine("t", 1)).isEqualTo(1);
    }
}
