/**
 * The contents of this file are subject to the license and copyright
 * detailed in the LICENSE and NOTICE files at the root of the source
 * tree and available online at
 *
 * http://www.dspace.org/license/
 */
package org.dspace.app.rest.repository;

import static org.apache.commons.lang3.StringUtils.isBlank;
import static org.dspace.content.clarin.ClarinLicense.Confirmation;

import java.io.IOException;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Objects;
import java.util.Set;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import jakarta.servlet.http.HttpServletRequest;
import org.apache.commons.lang3.StringUtils;
import org.dspace.app.rest.Parameter;
import org.dspace.app.rest.SearchRestMethod;
import org.dspace.app.rest.exception.DSpaceBadRequestException;
import org.dspace.app.rest.exception.PaginationException;
import org.dspace.app.rest.exception.UnprocessableEntityException;
import org.dspace.app.rest.model.ClarinLicenseLabelRest;
import org.dspace.app.rest.model.ClarinLicenseRest;
import org.dspace.authorize.AuthorizeException;
import org.dspace.content.MetadataField;
import org.dspace.content.clarin.ClarinLicense;
import org.dspace.content.clarin.ClarinLicenseLabel;
import org.dspace.content.clarin.ClarinUserRegistration;
import org.dspace.content.service.MetadataFieldService;
import org.dspace.content.service.MetadataValueService;
import org.dspace.content.service.clarin.ClarinLicenseService;
import org.dspace.content.service.clarin.ClarinUserRegistrationService;
import org.dspace.core.Context;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageImpl;
import org.springframework.data.domain.Pageable;
import org.springframework.data.rest.webmvc.ResourceNotFoundException;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.stereotype.Component;
import org.springframework.util.CollectionUtils;

/**
 * This is the repository responsible to manage Clarin License Rest object
 *
 * @author Milan Majchrak (milan.majchrak at dataquest.sk)
 */
@Component(ClarinLicenseRest.CATEGORY + "." + ClarinLicenseRest.PLURAL_NAME)
public class ClarinLicenseRestRepository extends DSpaceRestRepository<ClarinLicenseRest, Integer> {

    public static final String OPERATION_PATH_LICENSE_RESOURCE = "license";

    public static final String OPERATION_PATH_LICENSE_GRANTED = "granted";

    @Autowired
    ClarinLicenseService clarinLicenseService;
    @Autowired
    ObjectMapper objectMapper;

    @Autowired
    ClarinUserRegistrationService userRegistrationService;

    @Autowired
    MetadataFieldService metadataFieldService;

    @Autowired
    MetadataValueService metadataValueService;

    @Override
    @PreAuthorize("permitAll()")
    public ClarinLicenseRest findOne(Context context, Integer idValue) {
        ClarinLicense clarinLicense;
        try {
            clarinLicense = clarinLicenseService.find(context, idValue);
        } catch (SQLException e) {
            throw new RuntimeException(e.getMessage(), e);
        }

        if (Objects.isNull(clarinLicense)) {
            return null;
        }
        return converter.toRest(clarinLicense, utils.obtainProjection());
    }

    @SearchRestMethod(name = "byName")
    public Page<ClarinLicenseRest> findByName(@Parameter(value = "name", required = true) String name,
                                              Pageable pageable) {
        List<ClarinLicense> clarinLicenseList = new ArrayList<>();
        ClarinLicense clarinLicense;
        try {
            Context context = obtainContext();
            clarinLicense = clarinLicenseService.findByName(context, name);
            if (Objects.isNull(clarinLicense)) {
                return null;
            }
        } catch (SQLException e) {
            throw new RuntimeException(e.getMessage(), e);
        }
        clarinLicenseList.add(clarinLicense);
        try {
            return converter.toRestPage(clarinLicenseList, pageable, utils.obtainProjection());
        } catch (PaginationException pe) {
            return getEmptyPageForIncorrectPageable(pageable, clarinLicenseList.size());
        }
    }

    @SearchRestMethod(name = "byNameLike")
    public Page<ClarinLicenseRest> findByNameLike(@Parameter(value = "name", required = true) String name,
                                                  Pageable pageable) {
        List<ClarinLicense> clarinLicenseList = new ArrayList<>();
        try {
            Context context = obtainContext();
            clarinLicenseList.addAll(clarinLicenseService.findByNameLike(context, name));
            if (clarinLicenseList.isEmpty()) {
                return null;
            }
        } catch (SQLException e) {
            throw new RuntimeException(e.getMessage(), e);
        }
        try {
            return converter.toRestPage(clarinLicenseList, pageable, utils.obtainProjection());
        } catch (PaginationException pe) {
            return getEmptyPageForIncorrectPageable(pageable, clarinLicenseList.size());
        }
    }

    @Override
    @PreAuthorize("permitAll()")
    public Page<ClarinLicenseRest> findAll(Context context, Pageable pageable) {
        List<ClarinLicense> clarinLicenseList = new ArrayList<>();
        try {
            clarinLicenseList.addAll(clarinLicenseService.findAll(context));
            return converter.toRestPage(clarinLicenseList, pageable, utils.obtainProjection());
        } catch (SQLException | AuthorizeException e) {
            throw new RuntimeException(e.getMessage(), e);
        } catch (PaginationException pe) {
            return getEmptyPageForIncorrectPageable(pageable, clarinLicenseList.size());
        }
    }

    @Override
    @PreAuthorize("hasAuthority('ADMIN')")
    protected ClarinLicenseRest createAndReturn(Context context)
            throws AuthorizeException, SQLException {

        // parse request body
        ClarinLicenseRest clarinLicenseRest;
        try {
            clarinLicenseRest = new ObjectMapper().readValue(
                    getRequestService().getCurrentRequest().getHttpServletRequest().getInputStream(),
                    ClarinLicenseRest.class
            );
        } catch (IOException excIO) {
            throw new DSpaceBadRequestException("error parsing request body", excIO);
        }

        // validate fields
        if (isBlank(clarinLicenseRest.getName()) || isBlank(clarinLicenseRest.getDefinition())) {
            throw new UnprocessableEntityException("Clarin License name, definition, " +
                    "license label cannot be null or empty");
        }

        List<ClarinUserRegistration> userRegistrations = userRegistrationService.findByEPersonUUID(context,
                context.getCurrentUser().getID());
        // Do not allow to create a license by the user which doesn't have data in the `user_registration` table
        // because that could mean he is not logged in. That is not-logical situation, by theory it shouldn't happen.
        if (CollectionUtils.isEmpty(userRegistrations)) {
            throw new UnprocessableEntityException("Clarin License user registration, " +
                    "cannot be null");
        }
        ClarinUserRegistration userRegistration = userRegistrations.get(0);

        // create
        ClarinLicense clarinLicense;
        clarinLicense = clarinLicenseService.create(context);
        clarinLicense.setName(clarinLicenseRest.getName());
        clarinLicense.setLicenseLabels(this.getClarinLicenseLabels(clarinLicenseRest.getClarinLicenseLabel(),
                clarinLicenseRest.getExtendedClarinLicenseLabels()));
        clarinLicense.setDefinition(clarinLicenseRest.getDefinition());
        clarinLicense.setConfirmation(Confirmation.getConfirmation(clarinLicenseRest.getConfirmation()));
        clarinLicense.setRequiredInfo(clarinLicenseRest.getRequiredInfo());
        clarinLicense.setEperson(userRegistration);

        clarinLicenseService.update(context, clarinLicense);
        // return
        return converter.toRest(clarinLicense, utils.obtainProjection());
    }

    @Override
    @PreAuthorize("hasAuthority('ADMIN')")
    protected ClarinLicenseRest put(Context context, HttpServletRequest request, String apiCategory, String model,
                                    Integer id, JsonNode jsonNode) throws SQLException, AuthorizeException {

        ClarinLicenseRest clarinLicenseRest;
        try {
            clarinLicenseRest = objectMapper.treeToValue(jsonNode, ClarinLicenseRest.class);
        } catch (JsonProcessingException e) {
            throw new DSpaceBadRequestException("error parsing request body", e);
        }

        if (Objects.isNull(clarinLicenseRest)) {
            throw new RuntimeException("Cannot parse ClarinLicenseRest object from request.");
        }

        if (Objects.isNull(clarinLicenseRest.getClarinLicenseLabel()) ||
                Objects.isNull(clarinLicenseRest.getExtendedClarinLicenseLabels()) ||
                StringUtils.isBlank(clarinLicenseRest.getName()) ||
                StringUtils.isBlank(clarinLicenseRest.getDefinition())) {
            throw new UnprocessableEntityException("The ClarinLicense doesn't have required properties or some " +
                    "some property is null.");
        }

        ClarinLicense clarinLicense = clarinLicenseService.find(context, id);
        if (Objects.isNull(clarinLicense)) {
            throw new ResourceNotFoundException("Clarin License with id: " + id + " not found");
        }

        clarinLicense.setName(clarinLicenseRest.getName());
        clarinLicense.setRequiredInfo(clarinLicenseRest.getRequiredInfo());
        clarinLicense.setDefinition(clarinLicenseRest.getDefinition());
        clarinLicense.setConfirmation(Confirmation.getConfirmation(clarinLicenseRest.getConfirmation()));
        clarinLicense.setLicenseLabels(this.getClarinLicenseLabels(clarinLicenseRest.getClarinLicenseLabel(),
                clarinLicenseRest.getExtendedClarinLicenseLabels()));

        clarinLicenseService.update(context, clarinLicense);

        return converter.toRest(clarinLicense, utils.obtainProjection());
    }

    @Override
    @PreAuthorize("hasAuthority('ADMIN')")
    protected void delete(Context context, Integer id) throws AuthorizeException {

        try {
            ClarinLicense clarinLicense = clarinLicenseService.find(context, id);

            if (Objects.isNull(clarinLicense)) {
                throw new ResourceNotFoundException("Clarin license with id: " + id + " not found");
            }
            if (clarinLicense.getNonDeletedBitstreams() > 0 || isNamedByItem(context, clarinLicense)) {
                throw new DSpaceBadRequestException("Clarin License " + clarinLicense.getName() +
                        " is in use and cannot be deleted");
            }

            clarinLicenseService.delete(context, clarinLicense);
        } catch (SQLException e) {
            throw new RuntimeException("Error while trying to delete " + ClarinLicenseRest.NAME + " with id: " + id, e);
        }
    }

    /**
     * Whether an item, also a submission without files, names the license in {@code dc.rights}.
     */
    private boolean isNamedByItem(Context context, ClarinLicense clarinLicense) throws SQLException {
        MetadataField rights = metadataFieldService.findByElement(context, "dc", "rights", null);
        return metadataValueService.findByFieldAndValue(context, rights, clarinLicense.getName()).hasNext();
    }

    @Override
    public Class<ClarinLicenseRest> getDomainClass() {
        return ClarinLicenseRest.class;
    }

    private Set<ClarinLicenseLabel> getClarinLicenseLabels(ClarinLicenseLabelRest clarinLicenseLabelRest,
                                                           List<ClarinLicenseLabelRest> extendedClarinLicenseLabels) {
        Set<ClarinLicenseLabel> clarinLicenseLabels = new HashSet<>();

        clarinLicenseLabels.add(getClarinLicenseLabelFromRest(clarinLicenseLabelRest));
        extendedClarinLicenseLabels.forEach(cllr -> {
            clarinLicenseLabels.add(getClarinLicenseLabelFromRest(cllr));
        });

        return clarinLicenseLabels;
    }

    private ClarinLicenseLabel getClarinLicenseLabelFromRest(ClarinLicenseLabelRest clarinLicenseLabelRest) {
        ClarinLicenseLabel clarinLicenseLabel = new ClarinLicenseLabel();
        clarinLicenseLabel.setLabel(clarinLicenseLabelRest.getLabel());
        clarinLicenseLabel.setTitle(clarinLicenseLabelRest.getTitle());
        clarinLicenseLabel.setExtended(clarinLicenseLabelRest.isExtended());
        clarinLicenseLabel.setIcon(clarinLicenseLabelRest.getIcon());
        clarinLicenseLabel.setId(clarinLicenseLabelRest.getId());
        return clarinLicenseLabel;
    }

    private <R> Page<R> getEmptyPageForIncorrectPageable(Pageable pageable, int totalElements) {
        return new PageImpl<>(List.of(), pageable, totalElements);
    }

}
