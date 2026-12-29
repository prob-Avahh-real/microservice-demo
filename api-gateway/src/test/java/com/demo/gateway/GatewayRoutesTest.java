package com.demo.gateway;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webtestclient.autoconfigure.AutoConfigureWebTestClient;
import org.springframework.cloud.gateway.route.Route;
import org.springframework.cloud.gateway.route.RouteLocator;
import org.springframework.http.HttpHeaders;
import org.springframework.test.web.reactive.server.WebTestClient;

/**
 * 这个测试存在的意义：证明 application.yml 里的路由**真的被解析了**。
 *
 * <p>Spring Cloud Gateway 5.x 改了配置前缀（spring.cloud.gateway.server.webflux.*）。
 * 如果前缀写错，进程照样能启动、接口也不报错，只是「一条路由都没有」——
 * 这是最容易静默失败的地方，所以要用断言把它钉住。
 */
@SpringBootTest(
        webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
        properties = {
                "eureka.client.enabled=false",
                "spring.cloud.config.enabled=false",
                "spring.config.import="
        })
@AutoConfigureWebTestClient
class GatewayRoutesTest {

    @Autowired
    private RouteLocator routeLocator;

    @Autowired
    private WebTestClient webTestClient;

    @Test
    @DisplayName("两条业务路由都从配置加载出来了，且指向服务名而不是写死地址")
    void routesAreLoadedFromConfig() {
        List<Route> routes = routeLocator.getRoutes().collectList().block();

        assertThat(routes).isNotNull();
        assertThat(routes).extracting(Route::getId)
                .contains("order-service", "inventory-service");

        assertThat(routes).extracting(route -> route.getUri().toString())
                .contains("lb://order-service", "lb://inventory-service");
    }

    @Test
    @DisplayName("路由没有硬编码的 host:port（服务地址必须由注册中心解析）")
    void routesUseServiceDiscoveryNotHardcodedHosts() {
        List<Route> routes = routeLocator.getRoutes().collectList().block();

        assertThat(routes).isNotNull();
        assertThat(routes).allSatisfy(route ->
                assertThat(route.getUri().toString()).startsWith("lb://"));
    }

    @Test
    @DisplayName("CORS 预检只接受演示源，并暴露 X-Trace-Id / Idempotency-Key")
    void corsPreflightAllowsDemoOriginOnly() {
        webTestClient.options()
                .uri("/api/orders")
                .header(HttpHeaders.ORIGIN, "http://localhost:3000")
                .header(HttpHeaders.ACCESS_CONTROL_REQUEST_METHOD, "POST")
                .header(HttpHeaders.ACCESS_CONTROL_REQUEST_HEADERS, "Content-Type,Idempotency-Key,X-Trace-Id")
                .exchange()
                .expectHeader().valueEquals(HttpHeaders.ACCESS_CONTROL_ALLOW_ORIGIN, "http://localhost:3000")
                .expectHeader().value(HttpHeaders.ACCESS_CONTROL_EXPOSE_HEADERS, value ->
                        assertThat(value).contains("X-Trace-Id"));

        webTestClient.options()
                .uri("/api/orders")
                .header(HttpHeaders.ORIGIN, "https://evil.example")
                .header(HttpHeaders.ACCESS_CONTROL_REQUEST_METHOD, "POST")
                .exchange()
                .expectHeader().doesNotExist(HttpHeaders.ACCESS_CONTROL_ALLOW_ORIGIN);
    }

    @Test
    @DisplayName("网关会生成或透传 X-Trace-Id")
    void gatewayPropagatesTraceId() {
        webTestClient.get()
                .uri("/actuator/health")
                .header("X-Trace-Id", "gw-trace-001")
                .exchange()
                .expectHeader().valueEquals("X-Trace-Id", "gw-trace-001");
    }
}
