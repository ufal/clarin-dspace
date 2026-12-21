/**
 * The contents of this file are subject to the license and copyright
 * detailed in the LICENSE and NOTICE files at the root of the source
 * tree and available online at
 *
 * http://www.dspace.org/license/
 */
package org.dspace.app.rest.security.clarin;

import static org.dspace.authenticate.clarin.ClarinOidcAuthenticationBean.REGISTRATION_ID;
import static org.dspace.authenticate.clarin.ClarinOidcAuthenticationBean.START_BASE_PATH;
import static org.dspace.authenticate.clarin.ClarinOidcAuthenticationBean.START_PATH;

import java.io.IOException;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.Map;
import java.util.Set;
import java.util.function.Supplier;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import jakarta.servlet.http.HttpSession;
import org.apache.commons.lang3.StringUtils;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;
import org.dspace.app.rest.security.DSpaceAuthentication;
import org.dspace.app.rest.security.RestAuthenticationService;
import org.dspace.app.rest.utils.ContextUtil;
import org.dspace.authenticate.OidcAuthenticationBean;
import org.dspace.authenticate.clarin.ClarinOidcAuthentication;
import org.dspace.authenticate.clarin.ClarinOidcAuthenticationBean;
import org.dspace.services.ConfigurationService;
import org.dspace.services.factory.DSpaceServicesFactory;
import org.springframework.security.authentication.AuthenticationManager;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.AuthenticationException;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.oauth2.client.oidc.userinfo.OidcUserService;
import org.springframework.security.oauth2.client.registration.ClientRegistration;
import org.springframework.security.oauth2.client.registration.ClientRegistrationRepository;
import org.springframework.security.oauth2.client.registration.ClientRegistrations;
import org.springframework.security.oauth2.client.userinfo.DefaultOAuth2UserService;
import org.springframework.security.oauth2.client.web.DefaultOAuth2AuthorizationRequestResolver;
import org.springframework.security.oauth2.client.web.HttpSessionOAuth2AuthorizedClientRepository;
import org.springframework.security.oauth2.client.web.OAuth2AuthorizationRequestCustomizers;
import org.springframework.security.oauth2.client.web.OAuth2AuthorizationRequestResolver;
import org.springframework.security.oauth2.core.ClientAuthenticationMethod;
import org.springframework.security.oauth2.core.OAuth2AuthenticationException;
import org.springframework.security.oauth2.core.OAuth2Error;
import org.springframework.security.oauth2.core.endpoint.OAuth2AuthorizationRequest;
import org.springframework.security.oauth2.core.oidc.OidcScopes;
import org.springframework.security.oauth2.core.oidc.user.OidcUser;
import org.springframework.security.web.util.matcher.AntPathRequestMatcher;
import org.springframework.util.function.SingletonSupplier;

/**
 * CLARIN OIDC login on Spring Security's oauth2Login(). Spring does the whole OIDC
 * authorization code flow:
 * <ul>
 *     <li>GET {@link ClarinOidcAuthenticationBean#START_PATH}: state, nonce and PKCE (S256), kept in the HTTP
 *     session, then a redirect to the provider;</li>
 *     <li>GET {@link #CALLBACK_PATH} (the redirect URL registered at the provider): state check, code exchange with the
 *     code_verifier, ID token validation (signature against the JWKS, RS256 only, iss, aud, azp, exp, iat,
 *     nonce) and UserInfo (its sub must match the ID token's).</li>
 * </ul>
 * The verified OidcUser is then handed to the DSpace authentication chain, where
 * {@link ClarinOidcAuthenticationBean} decides which EPerson it is; DSpace issues its usual JWT. The session only
 * lives between the two requests above and is invalidated at the end of the login, successful or not.
 * <p>
 * Only installed when {@link ClarinOidcAuthentication} is enabled in the plugin sequence at startup: a deployment
 * using the stock OIDC plugin (or none) gets no additional filters. The callback has its own path, so the stock
 * OidcLoginFilter (registered in every deployment, on /api/authn/oidc) never sees it.
 */
public final class ClarinOidcLoginConfigurer {

    private static final Logger log = LogManager.getLogger(ClarinOidcLoginConfigurer.class);

    /**
     * Where the provider redirects back to: dspace.server.url + this must be registered at the provider.
     * It must be under /api/authn, like the stock /api/authn/oidc and /api/authn/shibboleth: the temporary
     * Authorization-cookie set here (by JWTTokenRestAuthenticationServiceImpl) has the Path /api/authn, and the UI
     * then has to send it to /api/authn/status and /api/authn/login.
     * Spring takes the registration from the pending authorization request, so the path doesn't need the
     * registration id.
     */
    public static final String CALLBACK_PATH = "/api/authn/oidc-callback";

    /**
     * The UI page (under dspace.ui.url) a failed login is redirected to: the generic failure of
     * ClarinShibbolethLoginFilter, for which the UI shows the help desk contact.
     */
    public static final String FAILURE_PATH = "/login?error=shibboleth-authentication-failed";

    private static final String REDIRECT_URL_SESSION_ATTRIBUTE =
            ClarinOidcLoginConfigurer.class.getName() + ".redirectUrl";

    private ClarinOidcLoginConfigurer() {
    }

    /**
     * Add the CLARIN OIDC login to the DSpace REST API security configuration, if {@link ClarinOidcAuthentication}
     * is enabled.
     *
     * @param http                      the DSpace REST API security configuration
     * @param authenticationManager     the DSpace authentication manager (EPerson authentication chain)
     * @param restAuthenticationService issues the DSpace JWT
     * @throws Exception from Spring's configurers
     */
    public static void configure(HttpSecurity http, AuthenticationManager authenticationManager,
                                 RestAuthenticationService restAuthenticationService) throws Exception {
        ConfigurationService configurationService = DSpaceServicesFactory.getInstance().getConfigurationService();
        if (!ClarinOidcAuthentication.isEnabled(configurationService)) {
            return;
        }
        log.info("CLARIN OIDC login enabled, provider redirect URL {}", redirectUri(configurationService));
        ClientRegistrationRepository registrations = new ClarinClientRegistrations(configurationService);

        http.oauth2Login(oauth2 -> oauth2
                .clientRegistrationRepository(registrations)
                // the provider's access token is not kept: this session is invalidated right after the login
                .authorizedClientRepository(new HttpSessionOAuth2AuthorizedClientRepository())
                // a custom login page keeps Spring from generating its own /login page
                .loginPage(START_PATH)
                .authorizationEndpoint(authorization -> authorization
                        .baseUri(START_BASE_PATH)
                        .authorizationRequestResolver(new StartResolver(registrations, configurationService)))
                .loginProcessingUrl(CALLBACK_PATH)
                .userInfoEndpoint(userInfo -> userInfo.oidcUserService(userInfoClient()))
                .successHandler((request, response, authentication) -> loginToDSpace(request, response,
                        authentication, authenticationManager, restAuthenticationService, configurationService))
                .failureHandler((request, response, exception) ->
                        fail(request, response, exception, configurationService)));
    }

    /** The redirect URL sent to the provider (authentication-oidc.redirect-url is the stock plugin's). */
    private static String redirectUri(ConfigurationService configurationService) {
        return configurationService.getProperty("dspace.server.url") + CALLBACK_PATH;
    }

    /**
     * Spring's UserInfo client (checks that UserInfo's sub is the ID token's). Like Spring's other calls to the
     * provider (discovery, JWKS, token), it uses the JDK's HTTP client without its own timeouts: those come from the
     * JVM-wide sun.net.client.defaultConnectTimeout/defaultReadTimeout (see the Dockerfile's JDK_JAVA_OPTIONS).
     */
    private static OidcUserService userInfoClient() {
        DefaultOAuth2UserService oauth2UserService = new DefaultOAuth2UserService();
        OidcUserService oidcUserService = new OidcUserService();
        oidcUserService.setOauth2UserService(userRequest -> {
            try {
                return oauth2UserService.loadUser(userRequest);
            } catch (IllegalArgumentException e) {
                // e.g. UserInfo without sub: Spring throws this instead of an OAuth2AuthenticationException,
                // which would escape the login filter as a 500 instead of a failed login
                throw new OAuth2AuthenticationException(new OAuth2Error("invalid_user_info_response",
                        e.getMessage(), null), e);
            }
        });
        // always call UserInfo (email, groups), not only when profile/email/address/phone scopes were granted
        oidcUserService.setAccessibleScopes(Collections.emptySet());
        return oidcUserService;
    }

    /**
     * Spring has verified the provider's response: log the user in to DSpace, like the stock OidcLoginFilter
     * does, and redirect to the page the login was started from.
     */
    private static void loginToDSpace(HttpServletRequest request, HttpServletResponse response,
                                      Authentication oidcAuthentication,
                                      AuthenticationManager authenticationManager,
                                      RestAuthenticationService restAuthenticationService,
                                      ConfigurationService configurationService) throws IOException {
        HttpSession session = request.getSession(false);
        String redirectUrl = session == null ? null : (String) session.getAttribute(REDIRECT_URL_SESSION_ATTRIBUTE);
        if (session != null) {
            // also drops the provider's access token
            session.invalidate();
        }
        // only the DSpace JWT represents the login, not Spring's OAuth2AuthenticationToken
        SecurityContextHolder.clearContext();
        // log in the user of this callback, so start from a new context, not from the one of an older token
        ContextUtil.abortContext(request);
        request.removeAttribute(ContextUtil.DSPACE_CONTEXT);

        request.setAttribute(OidcAuthenticationBean.OIDC_AUTH_ATTRIBUTE, OidcAuthenticationBean.OIDC_AUTH_ATTRIBUTE);
        // plain claim maps, so that dspace-api doesn't depend on Spring Security's OAuth2 classes
        OidcUser oidcUser = (OidcUser) oidcAuthentication.getPrincipal();
        request.setAttribute(ClarinOidcAuthenticationBean.ID_TOKEN_CLAIMS_ATTRIBUTE, oidcUser.getIdToken().getClaims());
        request.setAttribute(ClarinOidcAuthenticationBean.USER_INFO_CLAIMS_ATTRIBUTE,
                oidcUser.getUserInfo() != null ? oidcUser.getUserInfo().getClaims() : Map.of());
        DSpaceAuthentication dspaceAuthentication;
        try {
            // NOTE: the authentication is implicit (see ClarinOidcAuthenticationBean), so it's empty
            dspaceAuthentication = (DSpaceAuthentication) authenticationManager.authenticate(
                    new DSpaceAuthentication());
        } catch (AuthenticationException ex) {
            fail(request, response, ex, configurationService);
            return;
        }
        restAuthenticationService.addAuthenticationDataForUser(request, response, dspaceAuthentication, true);

        String target = ClarinOidcRedirectUrlValidator.validate(redirectUrl, configurationService);
        response.sendRedirect(target != null ? target : configurationService.getProperty("dspace.ui.url"));
    }

    /**
     * The callback is a top-level browser navigation, not an XHR, so a failure is a redirect to a UI page, as in
     * ClarinShibbolethLoginFilter: a login refused because its email belongs to an account it must not be linked to
     * goes to the duplicate-user page, any other failure (no email, invalid state, code or token, provider error)
     * to the login page with the error the UI shows the help desk contact for.
     */
    private static void fail(HttpServletRequest request, HttpServletResponse response, AuthenticationException ex,
                             ConfigurationService configurationService) throws IOException {
        HttpSession session = request.getSession(false);
        if (session != null) {
            session.invalidate();
        }
        // nothing of a failed login is kept (DSpaceRequestContextFilter doesn't run after the login filters)
        ContextUtil.abortContext(request);
        Object duplicateEmail = request.getAttribute(ClarinOidcAuthenticationBean.DUPLICATE_USER_ATTRIBUTE);
        if (duplicateEmail != null) {
            response.sendRedirect(configurationService.getProperty("dspace.ui.url") + "/login/duplicate-user?email="
                    + URLEncoder.encode(duplicateEmail.toString(), StandardCharsets.UTF_8));
            return;
        }
        // the OAuth2 error code (invalid_state_parameter, invalid_nonce, invalid_id_token, ...) is safe to log
        log.warn("CLARIN OIDC login failed: {}", ex instanceof OAuth2AuthenticationException
                ? ((OAuth2AuthenticationException) ex).getError() : ex.getMessage());
        response.sendRedirect(configurationService.getProperty("dspace.ui.url") + FAILURE_PATH);
    }

    /**
     * Spring's authorization request resolver, active only for the CLARIN OIDC login, with PKCE (Spring adds it
     * by default only for public clients; the nonce is added for the openid scope) and the page to return to.
     */
    private static final class StartResolver implements OAuth2AuthorizationRequestResolver {

        private final AntPathRequestMatcher startMatcher =
                new AntPathRequestMatcher(START_BASE_PATH + "/{registrationId}");
        private final DefaultOAuth2AuthorizationRequestResolver delegate;
        private final ConfigurationService configurationService;

        StartResolver(ClientRegistrationRepository registrations, ConfigurationService configurationService) {
            this.delegate = new DefaultOAuth2AuthorizationRequestResolver(registrations, START_BASE_PATH);
            this.delegate.setAuthorizationRequestCustomizer(OAuth2AuthorizationRequestCustomizers.withPkce());
            this.configurationService = configurationService;
        }

        @Override
        public OAuth2AuthorizationRequest resolve(HttpServletRequest request) {
            if (!startMatcher.matches(request)) {
                return null;
            }
            OAuth2AuthorizationRequest authorizationRequest = delegate.resolve(request);
            if (authorizationRequest != null) {
                // the UI passes the current page; validated here and again when used, never read from the callback
                request.getSession().setAttribute(REDIRECT_URL_SESSION_ATTRIBUTE, ClarinOidcRedirectUrlValidator
                        .validate(request.getParameter("redirectUrl"), configurationService));
            }
            return authorizationRequest;
        }

        @Override
        public OAuth2AuthorizationRequest resolve(HttpServletRequest request, String clientRegistrationId) {
            // only used by Spring for ClientAuthorizationRequiredException, i.e. not by the login
            return null;
        }
    }

    /**
     * The one client registration, from OIDC discovery of authentication-oidc.issuer, built on first use, so that
     * an unreachable provider doesn't break DSpace startup (a failed discovery isn't kept, the next login retries).
     * Changing the configuration needs a restart, as Spring caches the ID token decoder (with its JWKS URI and
     * audience) per registration ID anyway. Discovery and the JWKS fetch use Spring's own RestTemplates, timed out
     * by the JVM-wide defaults only.
     */
    private static final class ClarinClientRegistrations implements ClientRegistrationRepository {

        private final Supplier<ClientRegistration> registration;

        ClarinClientRegistrations(ConfigurationService configurationService) {
            registration = SingletonSupplier.of(() -> build(configurationService));
        }

        @Override
        public ClientRegistration findByRegistrationId(String registrationId) {
            return REGISTRATION_ID.equals(registrationId) ? registration.get() : null;
        }

        private static ClientRegistration build(ConfigurationService configurationService) {
            String issuer = configurationService.getProperty("authentication-oidc.issuer");
            String clientId = configurationService.getProperty("authentication-oidc.client-id");
            String clientSecret = configurationService.getProperty("authentication-oidc.client-secret");
            if (StringUtils.isAnyBlank(issuer, clientId, clientSecret)) {
                throw new IllegalStateException("authentication-oidc.issuer, client-id and client-secret "
                        + "must be set to use the CLARIN OIDC authentication");
            }
            Set<String> scopes = new LinkedHashSet<>(Arrays.asList(configurationService.getArrayProperty(
                    "authentication-oidc.scopes", new String[] {"openid", "email", "profile"})));
            scopes.add(OidcScopes.OPENID);
            // OIDC discovery; the configured issuer must be exactly the discovered "issuer"
            return ClientRegistrations.fromIssuerLocation(issuer)
                    .registrationId(REGISTRATION_ID)
                    .clientId(clientId)
                    .clientSecret(clientSecret)
                    .clientAuthenticationMethod(new ClientAuthenticationMethod(configurationService.getProperty(
                            "authentication-oidc.token-endpoint-auth-method",
                            ClientAuthenticationMethod.CLIENT_SECRET_POST.getValue())))
                    .redirectUri(redirectUri(configurationService))
                    .scope(scopes)
                    .build();
        }
    }
}
