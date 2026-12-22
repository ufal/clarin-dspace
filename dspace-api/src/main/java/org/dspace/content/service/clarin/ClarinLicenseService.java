/**
 * The contents of this file are subject to the license and copyright
 * detailed in the LICENSE and NOTICE files at the root of the source
 * tree and available online at
 *
 * http://www.dspace.org/license/
 */
package org.dspace.content.service.clarin;

import java.sql.SQLException;
import java.util.List;

import org.dspace.authorize.AuthorizeException;
import org.dspace.content.Bitstream;
import org.dspace.content.Bundle;
import org.dspace.content.Item;
import org.dspace.content.clarin.ClarinLicense;
import org.dspace.core.Context;

/**
 * Service interface class for the Clarin License object.
 * The implementation of this class is responsible for all business logic calls for the Clarin License object
 * and is autowired by spring
 *
 * @author Milan Majchrak (milan.majchrak at dataquest.sk)
 */
public interface ClarinLicenseService {

    /**
     * Create a new clarin license. Authorization is done inside this method.
     *
     * @param context @param context DSpace context object
     * @return the newly created clarin license
     * @throws SQLException       if database error
     * @throws AuthorizeException the user in not admin
     */
    ClarinLicense create(Context context) throws SQLException, AuthorizeException;

    /**
     * Create a new clarin license. Authorization is done inside this method.
     *
     * @param context       DSpace context object
     * @param clarinLicense new clarin license object data
     * @return the newly created clarin license
     * @throws SQLException       if database error
     * @throws AuthorizeException the user in not admin
     */
    ClarinLicense create(Context context, ClarinLicense clarinLicense) throws SQLException, AuthorizeException;

    /**
     * Find the clarin license object by id
     *
     * @param context DSpace context object
     * @param valueId id of the searching clarin license object
     * @return found clarin license object or null
     * @throws SQLException if database error
     */
    ClarinLicense find(Context context, int valueId) throws SQLException;

    /**
     * Find the Clarin License by the full clarin license name.
     *
     * @param context DSpace context object
     * @param name the full clarin license name
     * @return Clarin License with searching name.
     * @throws SQLException
     */
    ClarinLicense findByName(Context context, String name) throws SQLException;

    /**
     * Find the Clarin License by the substring of the clarin license name.
     *
     * @param context DSpace context object
     * @param name substring of the clarin license name
     * @return List of clarin licenses which contains searching string in it's name
     * @throws SQLException
     */
    List<ClarinLicense> findByNameLike(Context context, String name) throws SQLException;

    /**
     * Find Clarin Licenses by the license label.
     *
     * @param context DSpace context object
     * @param label the license label
     * @return List of clarin licenses which contain the specified license label.
     * @throws SQLException if database error
     */
    List<ClarinLicense> findByLabel(Context context, String label) throws SQLException;

    /**
     * Find the Clarin License which is named in the metadata of the item. When no license has that name, e.g. because
     * it was renamed, or the item does not have one link for each name, find the only license of the item's files. When
     * the files have none, use the name or the only license with the link from the metadata.
     *
     * @param context DSpace context object
     * @param item the item
     * @return the license or null
     * @throws SQLException if database error
     */
    ClarinLicense findByItem(Context context, Item item) throws SQLException;

    void addLicenseMetadataToItem(Context context, ClarinLicense clarinLicense, Item item) throws SQLException;

    void clearLicenseMetadataFromItem(Context context, Item item) throws SQLException;

    /**
     * Find the strictest license of the files of the item, the one which asks the user for the most.
     *
     * @param context DSpace context object
     * @param item the item
     * @return the strictest license of the ORIGINAL files of the item, or null when no file has a license
     * @throws SQLException if database error
     */
    ClarinLicense findStrictestFileLicense(Context context, Item item) throws SQLException;

    /**
     * Give a new ORIGINAL file the license of its item. When the metadata of the item do not name a license, the file
     * gets the strictest license of the other files of the item.
     *
     * @param context DSpace context object
     * @param item the item of the bundle, or null
     * @param bundle the bundle of the new file
     * @param bitstream the new file
     */
    void addClarinLicenseToBitstream(Context context, Item item, Bundle bundle, Bitstream bitstream);

    /**
     * Find all clarin license objects
     *
     * @param context DSpace context object
     * @return list of all clarin license objects
     * @throws SQLException       if database error
     * @throws AuthorizeException the user in not admin
     */
    List<ClarinLicense> findAll(Context context) throws SQLException, AuthorizeException;

    /**
     * Delete the clarin license by id. The id is retrieved from the passed clarin license object.
     *
     * @param context       DSpace context object
     * @param clarinLicense object to delete
     * @throws SQLException       if database error
     * @throws AuthorizeException the user in not admin
     */
    void delete(Context context, ClarinLicense clarinLicense) throws SQLException, AuthorizeException;

    /**
     * Update the clarin license object by id. The id is retrieved from passed clarin license object.
     *
     * @param context          DSpace context object
     * @param newClarinLicense with new clarin license object values
     * @throws SQLException       if database error
     * @throws AuthorizeException the user is not admin
     */
    void update(Context context, ClarinLicense newClarinLicense) throws SQLException, AuthorizeException;
}
