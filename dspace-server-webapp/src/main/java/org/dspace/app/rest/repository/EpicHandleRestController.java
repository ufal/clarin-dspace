/**
 * The contents of this file are subject to the license and copyright
 * detailed in the LICENSE and NOTICE files at the root of the source
 * tree and available online at
 *
 * http://www.dspace.org/license/
 */
package org.dspace.app.rest.repository;

import static org.dspace.handle.service.EpicHandleService.Handle;

import java.io.IOException;
import java.net.URI;
import java.net.URISyntaxException;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.stream.Collectors;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import jakarta.ws.rs.ProcessingException;
import jakarta.ws.rs.WebApplicationException;
import jakarta.ws.rs.core.Response;
import org.apache.commons.lang3.StringUtils;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;
import org.dspace.app.rest.converter.ConverterService;
import org.dspace.app.rest.exception.DSpaceBadRequestException;
import org.dspace.app.rest.exception.RepositoryMethodNotImplementedException;
import org.dspace.app.rest.model.EpicHandleRest;
import org.dspace.app.rest.model.hateoas.EpicHandleResource;
import org.dspace.app.rest.projection.Projection;
import org.dspace.app.rest.utils.Utils;
import org.dspace.core.Context;
import org.dspace.handle.service.EpicHandleService;
import org.dspace.services.ConfigurationService;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageImpl;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Pageable;
import org.springframework.data.rest.webmvc.ResourceNotFoundException;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.stereotype.Component;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestMethod;
import org.springframework.web.bind.annotation.RestController;

/**
 * Specialized controller created for ePIC handle.
 *
 * @author Milan Kuchtiak
 */
@RestController
@RequestMapping({EpicHandleRest.URI_PREFIX, EpicHandleRest.URI_PREFIX_PLURAL})
@Component(EpicHandleRest.CATEGORY + "." + EpicHandleRest.PLURAL_NAME)
public class EpicHandleRestController extends DSpaceRestRepository<EpicHandleRest, String> {
    private static final Logger log = LogManager.getLogger();
    private static final int DEFAULT_PAGE_SIZE = 10;

    @Autowired
    private ConverterService converter;
    @Autowired
    private EpicHandleService epicHandleService;
    @Autowired
    private Utils utils;
    @Autowired
    private ConfigurationService configurationService;

    // v9: DSpaceRestRepository.findOne no longer carries a base-class @PreAuthorize; without one here
    // the converter's security evaluation gets a null expression and every conversion 400s.
    @PreAuthorize("hasAuthority('ADMIN')")
    @Override
    public EpicHandleRest findOne(Context context, String s) {
        throw new RepositoryMethodNotImplementedException("Method not allowed!", "findOne");
    }

    @Override
    public Page<EpicHandleRest> findAll(Context context, Pageable pageable) {
        throw new RepositoryMethodNotImplementedException("Method not allowed!", "findAll");
    }

    @Override
    public Class<EpicHandleRest> getDomainClass() {
        return EpicHandleRest.class;
    }

    @PreAuthorize("hasAuthority('ADMIN')")
    @RequestMapping(method = RequestMethod.POST, path = "{prefix}")
    public ResponseEntity<EpicHandleResource> createHandle(@PathVariable String prefix, HttpServletRequest request)
            throws IOException, URISyntaxException {
        checkPidServiceConfigured();
        if (prefix == null || prefix.isEmpty()) {
            throw new DSpaceBadRequestException("Epic handle prefix cannot be empty string");
        }
        String subPrefix = request.getParameter("prefix");
        String subSuffix = request.getParameter("suffix");
        String url = request.getParameter("url");
        if (url == null) {
            throw new DSpaceBadRequestException("Epic handle URL is required");
        }
        try {
            String pid = epicHandleService.createHandle(prefix, subPrefix, subSuffix, url);
            return getResponseForNewHandle(request, pid, url, true);
        } catch (WebApplicationException ex) {
            throw toDSpaceException(ex);
        }
    }

    @PreAuthorize("hasAuthority('ADMIN')")
    @RequestMapping(method = RequestMethod.PUT, path = "{prefix}/{suffix}")
    public ResponseEntity<?> updateHandle(@PathVariable String prefix,
                                          @PathVariable String suffix,
                                          HttpServletRequest request) throws IOException, URISyntaxException {
        checkPidServiceConfigured();
        if (prefix == null || prefix.isEmpty()) {
            throw new DSpaceBadRequestException("Epic handle prefix cannot be empty string");
        }
        if (suffix == null || suffix.isEmpty()) {
            throw new DSpaceBadRequestException("Epic handle suffix cannot be empty string");
        }
        String url = request.getParameter("url");
        if (url == null) {
            throw new DSpaceBadRequestException("Epic handle URL is required");
        }
        try {
            String pid = epicHandleService.createOrUpdateHandle(prefix, suffix, url);
            if (pid == null) {
                // handle was updated
                return ResponseEntity.noContent().build();
            } else {
                // handle was created
                return getResponseForNewHandle(request, pid, url, false);
            }
        } catch (WebApplicationException ex) {
            throw toDSpaceException(ex);
        }
    }

    @PreAuthorize("hasAuthority('ADMIN')")
    @RequestMapping(method = RequestMethod.GET, path = "{prefix}/{suffix}")
    public EpicHandleResource getHandle(@PathVariable String prefix, @PathVariable String suffix) throws IOException {
        checkPidServiceConfigured();
        if (prefix == null || prefix.isEmpty()) {
            throw new DSpaceBadRequestException("Epic handle prefix cannot be empty string");
        }
        if (suffix == null || suffix.isEmpty()) {
            throw new DSpaceBadRequestException("Epic handle suffix cannot be empty string");
        }
        try {
            String url = epicHandleService.resolveURLForHandle(prefix, suffix);
            if (url == null) {
                throw new ResourceNotFoundException("Epic handle not found");
            }
            Handle handle = new Handle(prefix + "/" + suffix, url);
            return converter.toResource(toRest(handle, utils.obtainProjection()));
        } catch (WebApplicationException ex) {
            throw toDSpaceException(ex);
        }
    }

    @PreAuthorize("hasAuthority('ADMIN')")
    @RequestMapping(method = RequestMethod.GET, path = "{prefix}")
    public Page<EpicHandleResource> search(@PathVariable String prefix, HttpServletRequest request) throws IOException {
        checkPidServiceConfigured();
        if (prefix == null || prefix.isEmpty()) {
            throw new DSpaceBadRequestException("Epic handle prefix cannot be empty string");
        }
        String urlQuery = request.getParameter("url");
        int page = Optional.ofNullable(request.getParameter("page"))
                .map(p -> safeParseInt(p, 0)).orElse(0);
        int size = Optional.ofNullable(request.getParameter("size"))
                .map(p -> safeParseInt(p, DEFAULT_PAGE_SIZE)).orElse(DEFAULT_PAGE_SIZE);
        int totalElements = Optional.ofNullable(request.getParameter("totalElements"))
                .map(p -> safeParseInt(p, -1)).orElse(-1);
        boolean runCountSynchronously = Optional.ofNullable(request.getParameter("runCountSynchronously"))
                .map(Boolean::parseBoolean).orElse(false);
        try {
            if (totalElements >= 0) {
                // counting elements is not needed
                List<Handle> handles = epicHandleService.searchHandles(prefix, urlQuery, page + 1, size);
                return getPage(handles, page, size, totalElements);
            } else if (runCountSynchronously) {
                // first count elements, then search handles
                int count = epicHandleService.countHandles(prefix, urlQuery);
                List<Handle> handles = epicHandleService.searchHandles(prefix, urlQuery, page + 1, size);
                return getPage(handles, page, size, count);
            } else {
                // running totalElements count and search request asynchronously in 2 different threads
                CompletableFuture<ValueStorage<Integer>> future1 = CompletableFuture.supplyAsync(() -> {
                    try {
                        return new ValueStorage<>(epicHandleService.countHandles(prefix, urlQuery));
                    } catch (IOException ex) {
                        return new ValueStorage<>(ex);
                    } catch (WebApplicationException | ProcessingException ex) {
                        return new ValueStorage<>(ex);
                    }
                });
                CompletableFuture<ValueStorage<List<Handle>>> future2 = CompletableFuture.supplyAsync(() -> {
                    try {
                        return new ValueStorage<>(epicHandleService.searchHandles(prefix, urlQuery, page + 1, size));
                    } catch (IOException ex) {
                        return new ValueStorage<>(ex);
                    } catch (WebApplicationException | ProcessingException ex) {
                        return new ValueStorage<>(ex);
                    }
                });
                // wait for both threads to complete
                CompletableFuture.allOf(future1, future2).join();
                try {
                    int count = future1.get().getValue();
                    List<Handle> handles = future2.get().getValue();
                    return getPage(handles, page, size, count);
                } catch (InterruptedException | ExecutionException ex) {
                    throw new RuntimeException(ex);
                }
            }
        } catch (WebApplicationException ex) {
            throw toDSpaceException(ex);
        }
    }

    @PreAuthorize("hasAuthority('ADMIN')")
    @RequestMapping(method = RequestMethod.DELETE, path = "{prefix}/{suffix}")
    public ResponseEntity<?> deleteHandle(@PathVariable String prefix, @PathVariable String suffix)
            throws IOException {
        checkPidServiceConfigured();
        if (prefix == null || prefix.isEmpty()) {
            throw new DSpaceBadRequestException("Epic handle prefix cannot be empty string");
        }
        if (suffix == null || suffix.isEmpty()) {
            throw new DSpaceBadRequestException("Epic handle suffix cannot be empty string");
        }
        try {
            epicHandleService.deleteHandle(prefix, suffix);
            return ResponseEntity.noContent().build();
        } catch (WebApplicationException ex) {
            throw toDSpaceException(ex);
        }
    }

    /**
     * The admin page shows the message, so it has to say what is wrong with the ePIC service.
     */
    @ExceptionHandler({WebApplicationException.class, ProcessingException.class})
    protected void handlePidServiceException(HttpServletRequest request, HttpServletResponse response,
                                             RuntimeException ex) throws IOException {
        String message;
        if (ex instanceof ProcessingException) {
            message = "The ePIC PID service does not answer. Check lr.pid.service.url.";
            if (RequestMethod.POST.name().equals(request.getMethod())) {
                message += " Look for the handle in the list before you create it again.";
            }
        } else if (((WebApplicationException) ex).getResponse().getStatus()
                == Response.Status.UNAUTHORIZED.getStatusCode()) {
            message = "The ePIC PID service refused the login. Check lr.pid.service.user and lr.pid.service.pass.";
        } else {
            message = "The ePIC PID service answered with an error: " + ex.getMessage();
        }
        log.error(message, ex);
        response.sendError(HttpServletResponse.SC_BAD_GATEWAY, message);
    }

    /**
     * Without these properties every ePIC call fails, so answer with a message the admin page can show.
     */
    private void checkPidServiceConfigured() {
        if (StringUtils.isAnyBlank(configurationService.getProperty("lr.pid.service.url"),
                configurationService.getProperty("lr.pid.service.user"),
                configurationService.getProperty("lr.pid.service.pass"))) {
            throw new ResourceNotFoundException("The ePIC PID service is not configured. Set " +
                    "lr.pid.service.url, lr.pid.service.user and lr.pid.service.pass in the DSpace configuration.");
        }
    }

    private EpicHandleRest toRest(Handle handle, Projection projection) {
        return converter.toRest(handle, projection);
    }

    private Page<EpicHandleResource> getPage(List<Handle> handles, int page, int size, int totalElements) {
        Projection proj = utils.obtainProjection();
        List<EpicHandleResource> epicHandleResources = handles.stream()
                .map(h -> (EpicHandleResource) converter.toResource(toRest(h, proj)))
                .collect(Collectors.toList());
        return new PageImpl<>(epicHandleResources, PageRequest.of(page, size), totalElements);
    }

    private static RuntimeException toDSpaceException(WebApplicationException ex) {
        int responseStatus = ex.getResponse().getStatus();
        if (responseStatus == Response.Status.NOT_FOUND.getStatusCode()) {
            return new ResourceNotFoundException(ex.getMessage());
        } else if (responseStatus == Response.Status.BAD_REQUEST.getStatusCode()) {
            return new DSpaceBadRequestException(ex.getMessage());
        } else {
            return ex;
        }
    }

    private ResponseEntity<EpicHandleResource> getResponseForNewHandle(HttpServletRequest request,
                                                                       String pid,
                                                                       String url,
                                                                       boolean forPostRequest)
            throws URISyntaxException {
        Handle handle = new Handle(pid, url);
        EpicHandleResource handleResource = converter.toResource(toRest(handle, utils.obtainProjection()));
        // compute URL of created handle
        URI urlLocation = forPostRequest
                ? new URI(request.getRequestURL().toString() + pid.substring(pid.indexOf("/")))
                : new URI(request.getRequestURL().toString());
        return ResponseEntity.created(urlLocation).body(handleResource);
    }

    private static int safeParseInt(String str, int defaultValue) {
        try {
            return Integer.parseInt(str);
        } catch (NumberFormatException ex) {
            return defaultValue;
        }
    }

    /**
     * This class is used to store the response value, as well as possible exception, when requests are called
     * in a separate thread.
     *
     * @param <T> value to store
     */
    private static class ValueStorage<T> {
        T value;
        RuntimeException ex;
        IOException ie;

        ValueStorage(T value) {
            this.value = value;
        }

        ValueStorage(RuntimeException ex) {
            this.ex = ex;
        }

        ValueStorage(IOException ie) {
            this.ie = ie;
        }

        T getValue() throws IOException {
            if (ex != null) {
                throw ex;
            }
            if (ie != null) {
                throw ie;
            }
            return value;
        }
    }
}
