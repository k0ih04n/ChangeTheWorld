package changetheworld;

import static org.junit.jupiter.api.Assertions.*;

import java.util.List;
import org.junit.jupiter.api.Test;

class ConfigurationSchema3Test {
  @Test
  void migratesSchema1ExactRuleAndRoundTripsAsCurrentSchema() {
    Configuration migrated = Configuration.fromJson(legacy(1, "EXACT", ""));
    Rule rule = migrated.rules().getFirst();
    assertEquals(4, migrated.schemaVersion());
    assertEquals("443", rule.ports());
    assertEquals("GET", rule.methods());
    assertEquals(Rule.HostMode.EXACT, rule.hostMode());
    assertEquals(Rule.PathMode.EXACT, rule.pathMode());
    assertEquals(List.of(), rule.conditions());
    assertFalse(rule.inScopeOnly());
    assertEquals(Rule.ExecutionMode.UPSTREAM_RESPONSE, rule.executionMode());
    assertTrue(
        rule.compile()
            .matches(
                new MatchInput(
                    new Rule.Request("https", "EXAMPLE.TEST", 443, "GET", "/x?ignored=1"))));
    assertEquals(migrated, Configuration.fromJson(migrated.toJson()));
  }

  @Test
  void migratesSchema2RegexRuleWithoutLosingExecutionFields() {
    Configuration migrated =
        Configuration.fromJson(
            legacy(
                2,
                "REGEX",
                ",\"executionMode\":\"IMMEDIATE\",\"responseStatus\":202,\"responseHeaders\":\"X-Test: yes\""));
    Rule rule = migrated.rules().getFirst();
    assertEquals(4, migrated.schemaVersion());
    assertEquals(Rule.HostMode.REGEX, rule.hostMode());
    assertEquals(Rule.PathMode.REGEX, rule.pathMode());
    assertEquals(Rule.ExecutionMode.IMMEDIATE, rule.executionMode());
    assertEquals(202, rule.responseStatus());
    assertEquals("X-Test: yes", rule.responseHeaders());
    assertEquals(migrated, Configuration.fromJson(migrated.toJson()));
  }

  @Test
  void rejectsFutureSchemaWithoutReturningPartialConfiguration() {
    assertThrows(
        IllegalArgumentException.class,
        () -> Configuration.fromJson("{\"schemaVersion\":5,\"enabled\":true,\"debug\":false,\"rules\":[]}"));
  }

  private String legacy(int schema, String mode, String execution) {
    String host = mode.equals("REGEX") ? "example\\\\.test" : "example.test";
    return """
        {"schemaVersion":%d,"enabled":true,"debug":false,"rules":[{
          "id":"00000000-0000-0000-0000-000000000001","enabled":true,"name":"old",
          "protocol":"https","host":"%s","port":443,"method":"GET",
          "path":"/x","matchQuery":false,"mode":"%s","type":"INLINE_BODY",
          "content":"body","file":"","contentType":"","noCache":false%s
        }]}
        """.formatted(schema, host, mode, execution);
  }
}
