/**
 * The contents of this file are subject to the license and copyright
 * detailed in the LICENSE and NOTICE files at the root of the source
 * tree and available online at
 *
 * http://www.dspace.org/license/
 */
package org.dspace.app.statistics.clarin;

import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.sql.SQLException;

import jakarta.servlet.http.HttpServletRequest;
import org.apache.commons.lang3.StringUtils;
import org.apache.commons.validator.routines.InetAddressValidator;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;
import org.dspace.content.Bitstream;
import org.dspace.content.DSpaceObject;
import org.dspace.content.Item;
import org.dspace.content.service.BitstreamService;
import org.dspace.matomo.factory.MatomoRequestDetailsEnricher;
import org.dspace.matomo.model.MatomoRequestDetails;
import org.dspace.service.ClientInfoService;
import org.dspace.services.ConfigurationService;
import org.dspace.usage.UsageEvent;
import org.springframework.beans.factory.annotation.Autowired;

/**
 * Turns the Matomo hit of a file download into the hit CLARIN 7.x sent: a page view of
 * {@code <dspace.ui.url>/bitstream/handle/<handle>/<file name>} on the downloads site, with the item handle
 * in a custom dimension. Statistics built on the 7.x hits read only this format.
 * Does nothing unless {@code matomo.tracker.bitstream.site_id} is set.
 */
public class ClarinMatomoBitstreamEnricher implements MatomoRequestDetailsEnricher {

    private static final Logger log = LogManager.getLogger(ClarinMatomoBitstreamEnricher.class);
    private static final String ZIP_URI = ".*/api/core/items/[^/]+/allzip";

    private final ConfigurationService configurationService;
    private final BitstreamService bitstreamService;
    private final ClientInfoService clientInfoService;

    public ClarinMatomoBitstreamEnricher(@Autowired ConfigurationService configurationService,
                                         @Autowired BitstreamService bitstreamService,
                                         @Autowired ClientInfoService clientInfoService) {
        this.configurationService = configurationService;
        this.bitstreamService = bitstreamService;
        this.clientInfoService = clientInfoService;
    }

    @Override
    public MatomoRequestDetails enrich(UsageEvent usageEvent, MatomoRequestDetails details) {
        String siteId = configurationService.getProperty("matomo.tracker.bitstream.site_id");
        if (StringUtils.isBlank(siteId) || !(usageEvent.getObject() instanceof Bitstream bitstream)) {
            return details;
        }
        String handle = itemHandle(usageEvent, bitstream);
        if (StringUtils.isBlank(handle)) {
            return details;
        }
        HttpServletRequest request = usageEvent.getRequest();
        String name = StringUtils.isNotBlank(bitstream.getName())
            ? bitstream.getName() : bitstream.getID().toString();
        String url = configurationService.getProperty("dspace.ui.url") + "/bitstream/handle/" + handle + "/"
            + encode(name);
        String actionName = request.getRequestURI().matches(ZIP_URI)
            ? "Bitstream Download / Zip Archive" : "Bitstream Download / Single File";
        String dimensionId = configurationService.getProperty("matomo.custom.dimension.handle.id", "1");
        // Encode the free-text values, as the 7.x tracker library did, so a space, "&" or "#" stays one value.
        // An empty "download" is not sent, so Matomo stores a page view.
        return details.addParameter("idsite", siteId)
                      .addParameter("url", encode(url))
                      .addParameter("action_name", encode(actionName))
                      .addParameter("cip", clientIp(request))
                      .addParameter("ua", encodeHeader(request, "User-Agent"))
                      .addParameter("lang", encodeHeader(request, "Accept-Language"))
                      .addParameter("urlref", StringUtils.substringBefore(encodeHeader(request, "Referer"), "%3F"))
                      .addParameter("download", "")
                      .addParameter("dimension" + dimensionId, encode(handle))
                      .addParameter("bots", "1");
    }

    private String itemHandle(UsageEvent usageEvent, Bitstream bitstream) {
        try {
            DSpaceObject parent = bitstreamService.getParentObject(usageEvent.getContext(), bitstream);
            return parent instanceof Item ? parent.getHandle() : null;
        } catch (SQLException e) {
            log.error("Cannot find the item of the bitstream {}", bitstream.getID(), e);
            return null;
        }
    }

    /**
     * Matomo refuses the whole hit when the address of the visitor is not valid or comes without a token.
     */
    private String clientIp(HttpServletRequest request) {
        if (StringUtils.isBlank(configurationService.getProperty("matomo.async-client.token"))) {
            return "";
        }
        String ip = clientInfoService.getClientIp(request);
        return InetAddressValidator.getInstance().isValid(ip) ? ip : "";
    }

    private static String encodeHeader(HttpServletRequest request, String name) {
        return encode(StringUtils.defaultString(request.getHeader(name)));
    }

    private static String encode(String value) {
        return URLEncoder.encode(value, StandardCharsets.UTF_8);
    }
}
