package com.ibdev.bot.zara.projectmap;

import com.pengrad.telegrambot.TelegramBot;
import org.junit.jupiter.api.Test;
import org.mockito.Mockito;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.config.BeanDefinition;
import org.springframework.beans.factory.config.ConfigurableListableBeanFactory;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.context.event.EventListener;
import org.springframework.core.annotation.AnnotatedElementUtils;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.util.ClassUtils;
import org.springframework.util.ReflectionUtils;
import org.springframework.web.bind.annotation.RequestMethod;
import org.springframework.web.servlet.mvc.method.annotation.RequestMappingHandlerMapping;

import java.io.IOException;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Exports the live application context for the project map: every bean with its wiring, the HTTP
 * endpoints, scheduled tasks, event listeners and the OpenAPI document. Runs on H2 with Telegram mocked,
 * so it needs no Docker, database or network; the pre-commit hook copies its output from
 * {@code target/project-map/}.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT, properties = {
        "telegram.token=000:test-dummy",
        "spring.datasource.url=jdbc:h2:mem:projectmap;DB_CLOSE_DELAY=-1",
        "spring.datasource.driver-class-name=org.h2.Driver",
        "spring.datasource.username=sa",
        "spring.datasource.password=",
        "spring.jpa.properties.hibernate.dialect=org.hibernate.dialect.H2Dialect",
        "spring.jpa.hibernate.ddl-auto=create-drop",
        "logging.level.org.hibernate.SQL=warn",
        "zara.admin-chat-id=0"
})
class ProjectMapExportTest {

    private static final Path OUT = Path.of("target", "project-map");

    @MockitoBean
    TelegramBot telegramBot;

    @Autowired
    ConfigurableApplicationContext context;

    /**
     * Renders and checks all four files first and writes them only when every check passes, so a
     * failed export leaves nothing for the pre-commit hook to copy (the hook additionally refuses
     * the map when this test is not green).
     */
    @Test
    void exportsMapFiles() throws Exception {
        List<BeanInfo> beans = collectBeans();
        Map<String, String> files = new LinkedHashMap<>();
        files.put("beans.md", BeanMapRenderer.renderBeans(beans));
        files.put("bean-graph.puml", BeanMapRenderer.renderBeanGraph(beans));
        files.put("endpoints.md", EndpointRenderer.render(collectEndpoints(), collectEntryPoints(beans)));
        files.put("openapi.json", fetchOpenApi());

        String beansMd = files.get("beans.md");
        assertThat(beansMd).contains("### monitoringScheduler", "### subscriptionService");
        assertThat(beansMd.substring(beansMd.indexOf("### telegramBot")))
                .contains("- Note: mocked in the export (Telegram is not contacted).");
        assertThat(beansMd).doesNotContain("$$").doesNotContain("MockitoMock");
        assertThat(files.get("endpoints.md")).contains("| GET | /api/availability |", "| POST | /api/monitor/run |",
                "## Scheduled tasks", "AdminLifecycleNotifier#onStartup");
        assertThat(files.get("openapi.json")).contains("\"/api/availability\"").doesNotContain("\"servers\"");
        files.forEach((file, content) ->
                assertThat(content).as(file).doesNotContain("000:test-dummy").doesNotContain("zara_pass"));

        for (Map.Entry<String, String> file : files.entrySet()) {
            MapText.writeUtf8(OUT.resolve(file.getKey()), file.getValue());
        }
        assertThat(OUT.resolve("openapi.json")).exists();
    }

    /**
     * Every bean definition with its user type, origin and wiring. Only singletons that already exist
     * are inspected (for the Mockito check); {@code getBean} is never called, so the export creates
     * nothing the context did not.
     */
    private List<BeanInfo> collectBeans() {
        ConfigurableListableBeanFactory factory = context.getBeanFactory();
        List<BeanInfo> beans = new ArrayList<>();
        for (String name : factory.getBeanDefinitionNames()) {
            BeanDefinition definition = factory.getBeanDefinition(name);
            Object singleton = factory.containsSingleton(name) ? factory.getSingleton(name) : null;
            boolean mocked = singleton != null && Mockito.mockingDetails(singleton).isMock();
            Class<?> type = mocked
                    ? Mockito.mockingDetails(singleton).getMockCreationSettings().getTypeToMock()
                    : userClass(factory.getType(name, false));
            String factoryBeanName = definition.getFactoryBeanName();
            Class<?> factoryType = factoryBeanName == null ? null : userClass(factory.getType(factoryBeanName, false));
            String scope = definition.getScope() == null || definition.getScope().isEmpty() ? "singleton" : definition.getScope();
            beans.add(new BeanInfo(name, type == null ? null : type.getName(), scope,
                    origin(mocked, type, factoryType),
                    sorted(factory.getDependenciesForBean(name)), sorted(factory.getDependentBeans(name)), mocked));
        }
        return beans;
    }

    /**
     * A bean is the project's when its own class, or the configuration class whose factory method
     * creates it, lives in the base package. A mock stands in for a project bean the test replaced.
     */
    private static BeanOrigin origin(boolean mocked, Class<?> type, Class<?> factoryType) {
        if (mocked || inProject(type) || inProject(factoryType)) {
            return BeanOrigin.PROJECT;
        }
        if (isAutoConfiguration(type) || isAutoConfiguration(factoryType)) {
            return BeanOrigin.AUTO_CONFIGURATION;
        }
        return BeanOrigin.FRAMEWORK;
    }

    private static boolean inProject(Class<?> type) {
        return type != null && type.getName().startsWith(MapText.BASE_PACKAGE + ".");
    }

    private static boolean isAutoConfiguration(Class<?> type) {
        return type != null && type.getName().contains(".autoconfigure.");
    }

    /**
     * The class a reader would recognize: CGLIB subclasses unwrapped, and a JDK proxy (Spring Data
     * repositories) shown as the first interface it implements.
     */
    private static Class<?> userClass(Class<?> type) {
        if (type == null) {
            return null;
        }
        if (Proxy.isProxyClass(type) && type.getInterfaces().length > 0) {
            return type.getInterfaces()[0];
        }
        return ClassUtils.getUserClass(type);
    }

    private static List<String> sorted(String[] names) {
        return Arrays.stream(names).sorted().toList();
    }

    /**
     * One row per (HTTP method, path) of every handler declared in a project controller.
     */
    private List<EndpointInfo> collectEndpoints() {
        RequestMappingHandlerMapping mapping =
                context.getBean("requestMappingHandlerMapping", RequestMappingHandlerMapping.class);
        List<EndpointInfo> endpoints = new ArrayList<>();
        mapping.getHandlerMethods().forEach((info, handler) -> {
            if (!inProject(handler.getBeanType())) {
                return;
            }
            String handlerName = handler.getBeanType().getSimpleName() + "#" + handler.getMethod().getName();
            Set<RequestMethod> methods = info.getMethodsCondition().getMethods();
            List<String> httpMethods = methods.isEmpty()
                    ? List.of("ANY")
                    : methods.stream().map(RequestMethod::name).sorted().toList();
            for (String path : info.getPatternValues()) {
                httpMethods.forEach(method -> endpoints.add(new EndpointInfo(method, path, handlerName)));
            }
        });
        return endpoints;
    }

    /**
     * {@code @Scheduled} and {@code @EventListener} methods of project beans, read from annotations so
     * placeholders stay unresolved ({@code ${zara.monitor.period-ms}}): the map documents the knob,
     * not this machine's value.
     */
    private List<EntryPoint> collectEntryPoints(List<BeanInfo> beans) {
        Set<Class<?>> classes = new LinkedHashSet<>();
        ConfigurableListableBeanFactory factory = context.getBeanFactory();
        beans.stream()
                .filter(bean -> bean.origin() == BeanOrigin.PROJECT && !bean.mocked())
                .map(bean -> userClass(factory.getType(bean.name(), false)))
                .filter(ProjectMapExportTest::inProject)
                .forEach(classes::add);
        List<EntryPoint> entryPoints = new ArrayList<>();
        for (Class<?> type : classes) {
            for (Method method : ReflectionUtils.getUniqueDeclaredMethods(type, ReflectionUtils.USER_DECLARED_METHODS)) {
                String handler = type.getSimpleName() + "#" + method.getName();
                for (Scheduled scheduled : AnnotatedElementUtils.findMergedRepeatableAnnotations(method, Scheduled.class)) {
                    entryPoints.add(new EntryPoint("scheduled", handler, scheduleDetail(scheduled)));
                }
                EventListener listener = AnnotatedElementUtils.findMergedAnnotation(method, EventListener.class);
                if (listener != null) {
                    entryPoints.add(new EntryPoint("event", handler, eventDetail(listener, method)));
                }
            }
        }
        return entryPoints;
    }

    private static String scheduleDetail(Scheduled scheduled) {
        Map<String, String> attributes = new LinkedHashMap<>();
        attributes.put("cron", scheduled.cron());
        attributes.put("zone", scheduled.zone());
        attributes.put("fixedDelay", scheduled.fixedDelay() < 0 ? "" : Long.toString(scheduled.fixedDelay()));
        attributes.put("fixedDelayString", scheduled.fixedDelayString());
        attributes.put("fixedRate", scheduled.fixedRate() < 0 ? "" : Long.toString(scheduled.fixedRate()));
        attributes.put("fixedRateString", scheduled.fixedRateString());
        attributes.put("initialDelay", scheduled.initialDelay() < 0 ? "" : Long.toString(scheduled.initialDelay()));
        attributes.put("initialDelayString", scheduled.initialDelayString());
        return attributes.entrySet().stream()
                .filter(entry -> !entry.getValue().isEmpty())
                .map(entry -> entry.getKey() + "=" + entry.getValue())
                .collect(Collectors.joining(", "));
    }

    private static String eventDetail(EventListener listener, Method method) {
        if (listener.classes().length > 0) {
            return Arrays.stream(listener.classes()).map(Class::getSimpleName).collect(Collectors.joining(", "));
        }
        return method.getParameterCount() > 0 ? method.getParameterTypes()[0].getSimpleName() : "";
    }

    /**
     * springdoc's document for this context, normalized so the random port and key order do not
     * churn the committed file.
     */
    private String fetchOpenApi() throws IOException, InterruptedException {
        String port = context.getEnvironment().getRequiredProperty("local.server.port");
        try (HttpClient client = HttpClient.newHttpClient()) {
            HttpResponse<String> response = client.send(
                    HttpRequest.newBuilder(URI.create("http://localhost:" + port + "/v3/api-docs")).GET().build(),
                    HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
            assertThat(response.statusCode()).as("GET /v3/api-docs").isEqualTo(200);
            return OpenApiNormalizer.normalize(response.body());
        }
    }
}
