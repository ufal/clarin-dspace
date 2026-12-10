/**
 * The contents of this file are subject to the license and copyright
 * detailed in the LICENSE and NOTICE files at the root of the source
 * tree and available online at
 *
 * http://www.dspace.org/license/
 */
package org.dspace.app.rest;

import static org.dspace.app.rest.security.clarin.ClarinShibbolethLoginFilter.VERIFICATION_TOKEN_HEADER;

import java.io.IOException;
import java.sql.SQLException;
import java.time.ZoneOffset;
import java.util.List;
import java.util.TimeZone;
import java.util.function.Predicate;
import javax.annotation.PostConstruct;
import javax.servlet.Filter;

import org.apache.catalina.filters.RemoteIpFilter;
import org.apache.commons.lang3.StringUtils;
import org.dspace.app.rest.filter.DSpaceRequestContextFilter;
import org.dspace.app.rest.filter.IgnorableRangeRequestFilter;
import org.dspace.app.rest.model.hateoas.DSpaceLinkRelationProvider;
import org.dspace.app.rest.parameter.resolver.SearchFilterResolver;
import org.dspace.app.rest.utils.ApplicationConfig;
import org.dspace.app.rest.utils.DSpaceAPIRequestLoggingFilter;
import org.dspace.app.rest.utils.DSpaceConfigurationInitializer;
import org.dspace.app.rest.utils.DSpaceKernelInitializer;
import org.dspace.app.sitemap.GenerateSitemaps;
import org.dspace.app.solrdatabaseresync.SolrDatabaseResyncCli;
import org.dspace.app.util.DSpaceContextListener;
import org.dspace.google.GoogleAsyncEventListener;
import org.dspace.service.ClientInfoService;
import org.dspace.utils.servlet.DSpaceWebappServletFilter;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.boot.web.servlet.FilterRegistrationBean;
import org.springframework.boot.web.servlet.support.SpringBootServletInitializer;
import org.springframework.cache.annotation.EnableCaching;
import org.springframework.context.annotation.Bean;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.hateoas.server.LinkRelationProvider;
import org.springframework.lang.NonNull;
import org.springframework.scheduling.annotation.EnableScheduling;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.security.web.firewall.HttpFirewall;
import org.springframework.security.web.firewall.StrictHttpFirewall;
import org.springframework.web.context.request.RequestContextListener;
import org.springframework.web.cors.CorsConfiguration;
import org.springframework.web.method.support.HandlerMethodArgumentResolver;
import org.springframework.web.servlet.config.annotation.CorsRegistry;
import org.springframework.web.servlet.config.annotation.ResourceHandlerRegistry;
import org.springframework.web.servlet.config.annotation.ViewControllerRegistry;
import org.springframework.web.servlet.config.annotation.WebMvcConfigurer;

/**
 * Define the Spring Boot Application settings itself. This class takes the place
 * of a web.xml file, and configures all Filters/Listeners as methods (see below).
 * <p>
 * NOTE: Requires a Servlet 3.0 container, e.g. Tomcat 7.0 or above.
 * <p>
 * NOTE: This extends SpringBootServletInitializer in order to allow us to build
 * a deployable WAR file with Spring Boot. See:
 * http://docs.spring.io/spring-boot/docs/current/reference/htmlsingle/#howto-create-a-deployable-war-file
 *
 * @author Andrea Bollini (andrea.bollini at 4science.it)
 * @author Tim Donohue
 */
@SpringBootApplication
@EnableScheduling
@EnableCaching
public class Application extends SpringBootServletInitializer {

    private static final Logger log = LoggerFactory.getLogger(Application.class);

    @Autowired
    private ApplicationConfig configuration;

    @Autowired
    private GoogleAsyncEventListener googleAsyncEventListener;

    @Autowired
    private ClientInfoService clientInfoService;

    @Scheduled(cron = "${sitemap.cron:-}")
    public void generateSitemap() throws IOException, SQLException {
        GenerateSitemaps.generateSitemapsScheduled();
    }

    @Scheduled(cron = "${solr-database-resync.cron:-}")
    public void solrDatabaseResync() throws Exception {
        SolrDatabaseResyncCli.runScheduled();
    }

    @Scheduled(cron = "${google.analytics.cron:-}")
    public void sendGoogleAnalyticsEvents() {
        googleAsyncEventListener.sendCollectedEvents();
    }

    /**
     * Override the default SpringBootServletInitializer.configure() method,
     * passing it this Application class.
     * <p>
     * This is necessary to allow us to build a deployable WAR, rather than
     * always relying on embedded Tomcat.
     * <p>
     * See: http://docs.spring.io/spring-boot/docs/current/reference/htmlsingle/#howto-create-a-deployable-war-file
     *
     * @param application
     * @return
     */
    @Override
    protected SpringApplicationBuilder configure(SpringApplicationBuilder application) {
        // Pass this Application class, and our initializers for DSpace Kernel and Configuration
        // NOTE: Kernel must be initialized before Configuration
        return application.sources(Application.class)
                          .initializers(new DSpaceKernelInitializer(), new DSpaceConfigurationInitializer());
    }

    /**
     * Register the "DSpaceContextListener" so that it is loaded
     * for this Application.
     *
     * @return DSpaceContextListener
     */
    @Bean
    @Order(2)
    protected DSpaceContextListener dspaceContextListener() {
        // This listener initializes the DSpace Context object
        return new DSpaceContextListener();
    }

    /**
     * Register the DSpaceWebappServletFilter, which initializes the
     * DSpace RequestService / SessionService
     *
     * @return DSpaceWebappServletFilter
     */
    @Bean
    @Order(1)
    protected Filter dspaceWebappServletFilter() {
        return new DSpaceWebappServletFilter();
    }

    /**
     * Register the DSpaceRequestContextFilter, a Filter which checks for open
     * Context objects *after* a request has been fully processed, and closes them
     *
     * @return DSpaceRequestContextFilter
     */
    @Bean
    @Order(2)
    protected Filter dspaceRequestContextFilter() {
        return new DSpaceRequestContextFilter();
    }

    /**
     * Register the DSpaceAPIRequestLoggingFilter, a Filter that provides Mapped
     * Diagnostic Context for the DSpace Server Webapp
     *
     * @return DSpaceRequestContextFilter
     */
    @Bean
    @Order(3)
    protected Filter dspaceApiLoggingRequest() {
        return new DSpaceAPIRequestLoggingFilter();
    }

    /**
     * Register the IgnorableRangeRequestFilter, a Filter which lets a controller drop a Range
     * header that no longer applies
     *
     * @return IgnorableRangeRequestFilter
     */
    @Bean
    @Order(4)
    protected Filter ignorableRangeRequestFilter() {
        return new IgnorableRangeRequestFilter();
    }

    /* Regular expression matching one octet (0 to 255) of an IPv4 address */
    private static final String OCTET = "(?:25[0-5]|2[0-4]\\d|1\\d\\d|[1-9]?\\d)";

    /**
     * Loopback addresses (127.0.0.0/8 and the IPv6 loopback address), which a proxy on the same host may connect
     * from: always trusted by {@link #remoteIpFilter()} while "useProxies" is enabled, in addition to the trusted
     * proxies of {@link ClientInfoService}.
     */
    private static final String LOOPBACK_PROXIES =
        "127\\." + OCTET + "\\." + OCTET + "\\." + OCTET + "|0:0:0:0:0:0:0:1|::1";

    /**
     * The "internalProxies" pattern of {@link #remoteIpFilter()}: loopback and the trusted proxies of
     * {@link ClientInfoService}, or null (no address is trusted) when "useProxies" is disabled.
     *
     * @param clientInfoService the service holding the trusted proxies
     * @return the regular expression, or null
     */
    static String internalProxies(ClientInfoService clientInfoService) {
        if (!clientInfoService.isUseProxiesEnabled()) {
            return null;
        }
        // Loopback stays trusted even when no other trusted proxy could be read from the configuration
        String trustedProxies = clientInfoService.getTrustedProxiesRegex();
        return trustedProxies == null ? LOOPBACK_PROXIES : LOOPBACK_PROXIES + "|" + trustedProxies;
    }

    /**
     * Resolve the originating client address, scheme and host from the reverse proxy's X-Forwarded-*
     * headers, but only when the request arrives from a trusted proxy. The trusted proxies are loopback and those
     * of {@link ClientInfoService} ("proxies.trusted.ipranges", localhost and the UI/SSR address when
     * "proxies.trusted.include_ui_ip" is set), see {@link #internalProxies(ClientInfoService)}. When "useProxies"
     * is disabled no proxy is trusted and the forwarded headers are ignored. Registered with the highest
     * precedence (see {@link #remoteIpFilterRegistration(String)}), so the resolved values are available to every
     * downstream filter and controller (request.getRemoteAddr(), link generation, authentication, statistics).
     * Used together with server.forward-headers-strategy=NONE.
     *
     * @return the configured RemoteIpFilter
     */
    private Filter remoteIpFilter() {
        RemoteIpFilter remoteIpFilter = new RemoteIpFilter();
        remoteIpFilter.setInternalProxies(internalProxies(clientInfoService));
        remoteIpFilter.setRemoteIpHeader("x-forwarded-for");
        remoteIpFilter.setProtocolHeader("x-forwarded-proto");
        remoteIpFilter.setPortHeader("x-forwarded-port");
        remoteIpFilter.setHostHeader("x-forwarded-host");
        return remoteIpFilter;
    }

    /**
     * Register {@link #remoteIpFilter()} in the servlet container ahead of every other filter, including the
     * Spring Security filter chain, so that authentication, CSRF cookies and links see the resolved client
     * address, scheme and host. The filter is registered only here (it is not a bean of its own), because
     * Spring Boot does not apply an {@code @Order} annotation on a {@code @Bean} method when it registers a
     * plain Filter bean. The filter is disabled when server.forward-headers-strategy is set to another value than
     * NONE, to leave the X-Forwarded-* headers to that strategy.
     *
     * @param forwardHeadersStrategy the configured server.forward-headers-strategy
     * @return the registration of the RemoteIpFilter
     */
    @Bean
    protected FilterRegistrationBean<Filter> remoteIpFilterRegistration(
            @Value("${server.forward-headers-strategy:NONE}") String forwardHeadersStrategy) {
        FilterRegistrationBean<Filter> registration = new FilterRegistrationBean<>(remoteIpFilter());
        registration.setOrder(Ordered.HIGHEST_PRECEDENCE);
        // Like Spring Boot, ignore the case and surrounding blanks of the value (an empty value sets no strategy)
        String strategy = StringUtils.trimToEmpty(forwardHeadersStrategy);
        if (!strategy.isEmpty() && !"NONE".equalsIgnoreCase(strategy)) {
            log.warn("RemoteIpFilter is disabled, as server.forward-headers-strategy={} is not NONE: the X-Forwarded-* "
                         + "headers are not checked against the trusted proxies (proxies.trusted.ipranges)", strategy);
            registration.setEnabled(false);
        }
        return registration;
    }

    @Bean
    public RequestContextListener requestContextListener() {
        return new RequestContextListener();
    }

    @Bean
    protected LinkRelationProvider dspaceLinkRelationProvider() {
        return new DSpaceLinkRelationProvider();
    }

    /**
     * StrictHttpFirewall doesn't allow ISO header values by default. It could throw an error during Shibboleth
     * authentication if the user has UTF-8 characters in the name.
     * Updated allowedHeaderValues without any regex - it allows every character.
     * @return
     */
    @Bean
    public HttpFirewall allowUrlEncodedSlashHttpFirewall() {
        StrictHttpFirewall firewall = new StrictHttpFirewall();
        Predicate<String> test = (s) -> {
            return true;
        };

        firewall.setAllowedHeaderValues(test);
        return firewall;
    }

    @Bean
    public WebMvcConfigurer webMvcConfigurer() {

        return new WebMvcConfigurer() {
            /**
             * Create a custom CORS mapping for the DSpace REST API (/api/ paths), based on configured allowed origins.
             * @param registry CorsRegistry
             */
            @Override
            public void addCorsMappings(@NonNull CorsRegistry registry) {
                // Get allowed origins for api and iiif endpoints.
                // The actuator endpoints are configured using management.endpoints.web.cors.* properties
                String[] corsAllowedOrigins = configuration
                        .getCorsAllowedOrigins(configuration.getCorsAllowedOriginsConfig());
                String[] iiifAllowedOrigins = configuration
                        .getCorsAllowedOrigins(configuration.getIiifAllowedOriginsConfig());
                String[] signpostingAllowedOrigins = configuration
                        .getCorsAllowedOrigins(configuration.getSignpostingAllowedOriginsConfig());

                boolean corsAllowCredentials = configuration.getCorsAllowCredentials();
                boolean iiifAllowCredentials = configuration.getIiifAllowCredentials();
                boolean signpostingAllowCredentials = configuration.getSignpostingAllowCredentials();
                if (corsAllowedOrigins != null) {
                    registry.addMapping("/api/**").allowedMethods(CorsConfiguration.ALL)
                            // Set Access-Control-Allow-Credentials to "true" and specify which origins are valid
                            // for our Access-Control-Allow-Origin header
                            // for our Access-Control-Allow-Origin header
                            .allowCredentials(corsAllowCredentials).allowedOrigins(corsAllowedOrigins)
                            // Allow list of request preflight headers allowed to be sent to us from the client
                            .allowedHeaders("Accept", "Authorization", "Content-Type", "Origin", "X-On-Behalf-Of",
                                "X-Requested-With", "X-XSRF-TOKEN", "X-CORRELATION-ID", "X-REFERRER",
                                "x-recaptcha-token", VERIFICATION_TOKEN_HEADER)
                            // Allow list of response headers allowed to be sent by us (the server) to the client
                            .exposedHeaders("Authorization", "DSPACE-XSRF-TOKEN", "Location", "WWW-Authenticate");
                }
                if (iiifAllowedOrigins != null) {
                    registry.addMapping("/iiif/**").allowedMethods(CorsConfiguration.ALL)
                            // Set Access-Control-Allow-Credentials to "true" and specify which origins are valid
                            // for our Access-Control-Allow-Origin header
                            .allowCredentials(iiifAllowCredentials).allowedOrigins(iiifAllowedOrigins)
                            // Allow list of request preflight headers allowed to be sent to us from the client
                            .allowedHeaders("Accept", "Authorization", "Content-Type", "Origin", "X-On-Behalf-Of",
                                "X-Requested-With", "X-XSRF-TOKEN", "X-CORRELATION-ID", "X-REFERRER",
                                "x-recaptcha-token")
                            // Allow list of response headers allowed to be sent by us (the server) to the client
                            .exposedHeaders("Authorization", "DSPACE-XSRF-TOKEN", "Location", "WWW-Authenticate");
                }
                if (signpostingAllowedOrigins != null) {
                    registry.addMapping("/signposting/**").allowedMethods(CorsConfiguration.ALL)
                            // Set Access-Control-Allow-Credentials to "true" and specify which origins are valid
                            // for our Access-Control-Allow-Origin header
                            .allowCredentials(signpostingAllowCredentials).allowedOrigins(signpostingAllowedOrigins)
                            // Allow list of request preflight headers allowed to be sent to us from the client
                            .allowedHeaders("Accept", "Authorization", "Content-Type", "Origin", "X-On-Behalf-Of",
                                    "X-Requested-With", "X-XSRF-TOKEN", "X-CORRELATION-ID", "X-REFERRER",
                                    "x-recaptcha-token", "access-control-allow-headers")
                            // Allow list of response headers allowed to be sent by us (the server) to the client
                            .exposedHeaders("Authorization", "DSPACE-XSRF-TOKEN", "Location", "WWW-Authenticate");
                }
            }

            /**
             * Add a ViewController for the root path, to load HAL Browser
             * @param registry ViewControllerRegistry
             */
            @Override
            public void addViewControllers(ViewControllerRegistry registry) {
                // Ensure accessing the root path will load the index.html of the HAL Browser
                registry.addViewController("/").setViewName("forward:/index.html");
            }

            /**
             * Add a new ResourceHandler to allow us to use WebJars.org to pull in web dependencies
             * dynamically for HAL Browser, etc.
             * @param registry ResourceHandlerRegistry
             */
            @Override
            public void addResourceHandlers(ResourceHandlerRegistry registry) {
                // First, "mount" the Hal Browser resources at the /browser path
                // NOTE: the hal-browser directory uses the version of the Hal browser, so this needs to be synced
                // with the org.webjars.hal-browser version in the POM
                registry
                    .addResourceHandler("/browser/**")
                    .addResourceLocations("/webjars/hal-browser/ad9b865/");

                // Make all other Webjars available off the /webjars path
                registry
                    .addResourceHandler("/webjars/**")
                    .addResourceLocations("/webjars/");
            }

            @Override
            public void addArgumentResolvers(@NonNull List<HandlerMethodArgumentResolver> argumentResolvers) {
                argumentResolvers.add(new SearchFilterResolver());
            }
        };
    }

    @PostConstruct
    public void setDefaultTimezone() {
        // Set the default timezone in Spring Boot to UTC.
        // This ensures that Spring Boot doesn't attempt to change the timezone of dates that are read from the
        // database (via Hibernate). We store all dates in the database as UTC.
        TimeZone.setDefault(TimeZone.getTimeZone(ZoneOffset.UTC));
    }
}
