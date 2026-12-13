package io.effective.retrieval.tests;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;

/**
 * Feature 504: a synthetic {@code com.acme} project in which XML producers meet multi-line start
 * tags. Line numbers in the comments are the 1-based line of each start tag's opening
 * {@code <}; the tests assert them exactly.
 */
final class XmlStartTagLinesFixture {

    static final String REGISTRY = "config/api-registry.xml";
    static final String STRUTS = "src/main/resources/struts.xml";
    static final String SECURITY = "src/main/resources/applicationContext-security.xml";
    static final String WEB_XML = "src/main/webapp/WEB-INF/web.xml";
    static final String MAPPER = "src/main/resources/com/acme/OrderMapper.xml";
    static final String BEANS = "src/main/resources/beans.xml";
    static final String SETTINGS = "config/acme-settings.xml";
    static final String STRUTS1 = "src/main/resources/struts-config.xml";
    static final String TEMPLATE = "src/main/webapp/WEB-INF/ftl/orders.ftl";
    static final String ENTITYMODEL = "entitydef/entitymodel.xml";
    static final String ENTITYMODEL_GHOST = "entitydef/entitymodel-ghost.xml";
    static final String TESTDEF = "applications/acme/testdef/acmetests.xml";
    static final String TESTDEF_GHOST = "applications/acme/testdef/ghosttests.xml";
    static final String HBM = "src/main/resources/com/acme/Invoice.hbm.xml";
    static final String DOCTYPE_MAPPER = "src/main/resources/com/acme/InvoiceMapper.xml";

    private XmlStartTagLinesFixture() {
    }

    static void writeAll(Path root) throws IOException {
        writeProfile(root);
        writeJava(root);
        writeRegistry(root);
        writeStruts(root);
        writeSecurity(root);
        writeWebXml(root);
        writeMapper(root);
        writeBeans(root);
        writeSettings(root);
        writeStruts1(root);
        writeOfbiz(root);
        writeHibernate(root);
    }

    static void writeProfile(Path root) throws IOException {
        write(root, "retrieval-profile.yml", """
                pluginSettings:
                  entrypoint-xml:
                    rules:
                      - name: acme.registry
                        files: ["**/api-registry.xml"]
                        element: service
                        idAttributes: [name]
                        handler:
                          classAttribute: handler
                          methodAttribute: method
                  xml-fallback:
                    files: ["**/acme-settings.xml"]
                """);
    }

    static void writeJava(Path root) throws IOException {
        java(root, "OrderService", "public class OrderService {\n"
                + "  private OrderRepository repository;\n"
                + "  public void setRepository(OrderRepository repository) { this.repository = repository; }\n"
                + "  public String submit() { return \"ok\"; }\n"
                + "}\n");
        java(root, "PingService", "public class PingService { public String ping() { return \"pong\"; } }\n");
        java(root, "OrderRepository", "public class OrderRepository { }\n");
        java(root, "OrderAction", "public class OrderAction { public String execute() { return \"success\"; } }\n");
        java(root, "PingAction", "public class PingAction { public String execute() { return \"success\"; } }\n");
        java(root, "OrderServlet", "public class OrderServlet extends javax.servlet.http.HttpServlet { }\n");
        java(root, "OrderMapper", "public interface OrderMapper {\n"
                + "  String findOrder(long id);\n"
                + "  int countOrders();\n"
                + "}\n");
        java(root, "LegacyOrderAction", "public class LegacyOrderAction { }\n");
        java(root, "OrderTests", "public class OrderTests { }\n");
        java(root, "Invoice", "public class Invoice { private Long id; }\n");
        java(root, "InvoiceMapper", "public interface InvoiceMapper {\n"
                + "  long findInvoice(long id);\n"
                + "}\n");
        // OFBiz delegator calls: link targets in the plain and the FR-010 entitymodel files.
        write(root, "src/main/java/com/acme/dao/AcmeCalls.java", """
                package com.acme.dao;

                import org.apache.ofbiz.entity.Delegator;

                public class AcmeCalls {
                    private final Delegator delegator;

                    public AcmeCalls(Delegator delegator) {
                        this.delegator = delegator;
                    }

                    public Object step() {
                        return delegator.findOne("SalaryStep", false, "salaryStepSeqId", "1");
                    }

                    public Object clock() {
                        return delegator.findOne("Clock", false, "clockId", "1");
                    }
                }
                """);
    }

    /** The brief's shape: submitOrder spans 40..43 (start tag 40..42), ping is one line at 44. */
    static void writeRegistry(Path root) throws IOException {
        StringBuilder xml = new StringBuilder();
        xml.append("<?xml version=\"1.0\" encoding=\"UTF-8\"?>\n");             // 1
        xml.append("<registry xmlns=\"urn:acme:registry\">\n");                 // 2
        xml.append("  <!--\n");                                                 // 3
        for (int line = 4; line <= 38; line++) {
            xml.append("    acme registry notes, line ").append(line).append('\n');
        }
        xml.append("  -->\n");                                                  // 39
        xml.append("  <service name=\"submitOrder\"\n");                        // 40
        xml.append("           handler=\"com.acme.OrderService\"\n");           // 41
        xml.append("           method=\"submit\">\n");                          // 42
        xml.append("  </service>\n");                                           // 43
        xml.append("  <service name=\"ping\" handler=\"com.acme.PingService\" method=\"ping\"/>\n"); // 44
        xml.append("</registry>\n");                                            // 45
        write(root, REGISTRY, xml.toString());
    }

    static void writeStruts(Path root) throws IOException {
        write(root, STRUTS, """
                <struts>
                  <package name="acme" extends="struts-default">
                    <action
                        name="submitOrder"
                        class="com.acme.OrderAction">
                      <result
                          name="success">/order.jsp</result>
                    </action>
                    <action name="ping" class="com.acme.PingAction"/>
                  </package>
                </struts>
                """);
        // action submitOrder: '<' 3, tag end 5; result: '<' 6, tag end 7; action ping: 9.
    }

    static void writeSecurity(Path root) throws IOException {
        write(root, SECURITY, """
                <beans:beans xmlns="http://www.springframework.org/schema/security"
                    xmlns:beans="http://www.springframework.org/schema/beans">
                  <http>
                    <intercept-url
                        pattern="/admin/**"
                        access="ROLE_ADMIN"/>
                    <intercept-url pattern="/public/**" access="permitAll"/>
                    <intercept-url
                        pattern="/submitOrder" access="ROLE_USER"/>
                  </http>
                </beans:beans>
                """);
        // intercept-url /admin/**: '<' 4, tag end 6; /public/**: 7; /submitOrder: '<' 8, tag end 9
        // (it protects the Struts 2 action submitOrder).
    }

    static void writeWebXml(Path root) throws IOException {
        write(root, WEB_XML, """
                <web-app xmlns="http://xmlns.jcp.org/xml/ns/javaee"
                         version="3.1">
                  <servlet
                      id="orderServlet">
                    <servlet-name>orders</servlet-name>
                    <servlet-class>com.acme.OrderServlet</servlet-class>
                  </servlet>
                  <servlet-mapping>
                    <servlet-name>orders</servlet-name>
                    <url-pattern
                        >/orders/*</url-pattern>
                  </servlet-mapping>
                </web-app>
                """);
        // servlet: '<' 3, tag end 4; url-pattern: '<' 10, tag end 11.
    }

    static void writeMapper(Path root) throws IOException {
        write(root, MAPPER, """
                <?xml version="1.0" encoding="UTF-8"?>
                <mapper
                    namespace="com.acme.OrderMapper">
                  <select
                      id="findOrder"
                      resultType="java.lang.String">
                    SELECT name FROM ACME_ORDERS WHERE id = #{id}
                  </select>
                  <select id="countOrders" resultType="int">SELECT count(*) FROM ACME_ORDERS</select>
                </mapper>
                """);
        // mapper: '<' 2, tag end 3; findOrder: '<' 4, tag end 6, end 8; countOrders: 9.
        write(root, DOCTYPE_MAPPER, """
                <?xml version="1.0" encoding="UTF-8"?>
                <!DOCTYPE mapper
                  PUBLIC "-//mybatis.org//DTD Mapper 3.0//EN"
                  "http://mybatis.org/dtd/mybatis-3-mapper.dtd">
                <mapper
                    namespace="com.acme.InvoiceMapper">
                  <select
                      id="findInvoice"
                      resultType="long">
                    SELECT total FROM ACME_INVOICES WHERE id = #{id}
                  </select>
                </mapper>
                """);
        // The standard public DOCTYPE: mapper '<' 5, tag end 6; findInvoice '<' 7, tag end 9, end 11.
    }

    static void writeBeans(Path root) throws IOException {
        write(root, BEANS, """
                <beans xmlns="http://www.springframework.org/schema/beans">
                  <bean
                      id="orderService"
                      class="com.acme.OrderService">
                    <property
                        name="repository"
                        ref="orderRepository"/>
                  </bean>
                  <bean id="orderRepository" class="com.acme.OrderRepository"/>
                  <bean id="orderAction" class="com.acme.OrderAction"/>
                </beans>
                """);
        // bean orderService: '<' 2, tag end 4, end 8; property: '<' 5, tag end 7; orderRepository: 9;
        // orderAction: 10 (it backs the Struts 2 action submitOrder by class).
    }

    static void writeSettings(Path root) throws IOException {
        write(root, SETTINGS, """
                <settings>
                  <entry
                      key="timeout"
                      value="30"/>
                </settings>
                """);
        // entry: '<' 2, tag end 4.
    }

    /** Struts 1: a multi-line action whose multi-line forward renders a FreeMarker template. */
    static void writeStruts1(Path root) throws IOException {
        write(root, STRUTS1, """
                <struts-config>
                  <action-mappings>
                    <action
                        path="/orders"
                        type="com.acme.LegacyOrderAction">
                      <forward
                          name="list"
                          path="/WEB-INF/ftl/orders.ftl"/>
                    </action>
                  </action-mappings>
                </struts-config>
                """);
        // action /orders: '<' 3, tag end 5, closing tag 9; forward: '<' 6, tag end 8.
        write(root, TEMPLATE, "<#-- acme orders -->\n<p>${orders?size}</p>\n");
    }

    /**
     * OFBiz entitymodel and testdef: a plain file each (corrected lines) and a file whose DTD declares
     * a markup entity (FR-010: the merge base's lines, including the entity-born element at the
     * processing instruction's line and the coordinate-collision shape).
     */
    static void writeOfbiz(Path root) throws IOException {
        write(root, ENTITYMODEL, """
                <?xml version="1.0" encoding="UTF-8"?>
                <entitymodel>
                  <entity entity-name="OrderHeader" package-name="org.acme.order"/>
                  <entity
                      entity-name="SalaryStep"
                      table-name="SALARY_STEP_NEW"
                      package-name="org.acme.hr">
                  </entity>
                </entitymodel>
                """);
        // OrderHeader: 3; SalaryStep: '<' 4, tag end 7.
        write(root, ENTITYMODEL_GHOST, "<?p abcdefghijklmnopqrs?>\n"
                + "<!DOCTYPE entitymodel [<!ENTITY e \"<entity entity-name='Ghost'/>\">]>\n"
                + "<entitymodel>&e;\n"
                + "  <entity\n"
                + "      entity-name=\"Clock\" table-name=\"ACME_CLOCK_B\"/>\n"
                + "</entitymodel>\n");
        // FR-010: Clock '<' 4, tag end 5, cited 5 as at the merge base; Ghost cited 1.
        write(root, TESTDEF, """
                <?xml version="1.0" encoding="UTF-8"?>
                <test-suite suite-name="acmetests">
                  <test-case case-name="orders">
                    <junit-test-suite
                        class-name="com.acme.OrderTests"/>
                  </test-case>
                </test-suite>
                """);
        // junit-test-suite: '<' 4, tag end 5.
        write(root, TESTDEF_GHOST, "<?p abcdefghijklmnopqrstuvwxyz0123456789?>\n"
                + "<!DOCTYPE test-suite [<!ENTITY e \"<junit-test-suite class-name='com.acme.GhostTests'/>\">]>\n"
                + "<test-suite suite-name=\"ghost\">&e;\n"
                + "  <junit-test-suite\n"
                + "      class-name=\"com.acme.ClockTests\"/>\n"
                + "</test-suite>\n");
        // FR-010: ClockTests '<' 4, tag end 5, cited [5,5] as at the merge base; GhostTests cited 1.
    }

    static void writeHibernate(Path root) throws IOException {
        write(root, HBM, """
                <hibernate-mapping package="com.acme">
                  <class
                      name="Invoice"
                      table="ACME_INVOICES">
                    <id name="id"/>
                  </class>
                </hibernate-mapping>
                """);
        // class Invoice: '<' 2, tag end 4, closing tag 6 (the old backward scan already found 2).
    }

    private static void java(Path root, String simpleName, String body) throws IOException {
        write(root, "src/main/java/com/acme/" + simpleName + ".java", "package com.acme;\n" + body);
    }

    static void write(Path root, String relativePath, String content) throws IOException {
        Path file = root.resolve(relativePath);
        Files.createDirectories(file.getParent());
        Files.writeString(file, content, StandardCharsets.UTF_8);
    }
}
