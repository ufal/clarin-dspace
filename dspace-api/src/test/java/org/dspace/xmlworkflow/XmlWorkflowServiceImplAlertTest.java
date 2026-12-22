/**
 * The contents of this file are subject to the license and copyright
 * detailed in the LICENSE and NOTICE files at the root of the source
 * tree and available online at
 *
 * http://www.dspace.org/license/
 */
package org.dspace.xmlworkflow;

import static org.junit.Assert.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.mockStatic;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.util.List;
import java.util.Locale;
import java.util.UUID;

import jakarta.mail.Address;
import jakarta.mail.MessagingException;
import jakarta.mail.SendFailedException;
import jakarta.mail.internet.AddressException;
import jakarta.mail.internet.InternetAddress;
import org.dspace.content.Collection;
import org.dspace.content.Item;
import org.dspace.core.Context;
import org.dspace.core.Email;
import org.dspace.core.I18nUtil;
import org.dspace.eperson.EPerson;
import org.dspace.xmlworkflow.storedcomponents.XmlWorkflowItem;
import org.eclipse.angus.mail.smtp.SMTPSendFailedException;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.mockito.MockedStatic;

/**
 * Unit tests for {@link XmlWorkflowServiceImpl#alertUsersOnTaskActivation}.
 * An address rejected by the mail server must not prevent other recipients from being notified.
 */
public class XmlWorkflowServiceImplAlertTest {

    private static final String TEMPLATE_FILE = "submit_task";

    private MockedStatic<Email> emailStatic;
    private MockedStatic<I18nUtil> i18nStatic;
    private Context context;
    private XmlWorkflowItem wfi;
    private final XmlWorkflowServiceImpl service = new XmlWorkflowServiceImpl();

    @Before
    public void setUp() {
        emailStatic = mockStatic(Email.class);
        i18nStatic = mockStatic(I18nUtil.class);
        i18nStatic.when(() -> I18nUtil.getEmailFilename(any(), anyString())).thenReturn(TEMPLATE_FILE);

        context = mock(Context.class);
        when(context.getCurrentLocale()).thenReturn(Locale.ENGLISH);
        Item item = mock(Item.class);
        when(item.getID()).thenReturn(UUID.randomUUID());
        wfi = mock(XmlWorkflowItem.class);
        when(wfi.getItem()).thenReturn(item);
        when(wfi.getID()).thenReturn(1);
    }

    @After
    public void tearDown() {
        emailStatic.close();
        i18nStatic.close();
    }

    private EPerson ePerson(String email) {
        EPerson ePerson = mock(EPerson.class);
        when(ePerson.getEmail()).thenReturn(email);
        when(ePerson.getID()).thenReturn(UUID.randomUUID());
        return ePerson;
    }

    private static SendFailedException refusedAddress() throws Exception {
        return new SendFailedException("Invalid Addresses", null, null, null,
                new Address[] {new InternetAddress("test1@example.org")});
    }

    @Test
    public void refusedSenderIsTriedOnlyOnce() throws Exception {
        Email mail = mock(Email.class);
        doThrow(new SMTPSendFailedException("MAIL", 553, "553 sender rejected", null, null, null, null))
                .when(mail).send();
        emailStatic.when(() -> Email.getEmail(TEMPLATE_FILE)).thenReturn(mail);

        assertThrows(SendFailedException.class, () -> service.alertUsersOnTaskActivation(context, wfi,
                "submit_task", List.of(ePerson("test1@example.org"), ePerson("admin@example.com")), "title"));
        verify(mail).send();
    }

    @Test
    public void failingMailServerAfterASentMailIsNotReported() throws Exception {
        Email accepted = mock(Email.class);
        Email failed = mock(Email.class);
        Email notTried = mock(Email.class);
        doThrow(new MessagingException("Could not connect to SMTP host")).when(failed).send();
        emailStatic.when(() -> Email.getEmail(TEMPLATE_FILE)).thenReturn(accepted, failed, notTried);

        service.alertUsersOnTaskActivation(context, wfi, "submit_task", List.of(ePerson("admin@example.com"),
                ePerson("test1@example.org"), ePerson("test2@example.org")), "title");

        verify(accepted).send();
        verify(failed).send();
        verify(notTried, never()).send();
    }

    @Test
    public void invalidSenderAddressIsTriedOnlyOnce() throws Exception {
        Email mail = mock(Email.class);
        doThrow(new AddressException("Illegal address", "bad@@sender")).when(mail).send();
        emailStatic.when(() -> Email.getEmail(TEMPLATE_FILE)).thenReturn(mail);

        assertThrows(AddressException.class, () -> service.alertUsersOnTaskActivation(context, wfi,
                "submit_task", List.of(ePerson("test1@example.org"), ePerson("admin@example.com")), "title"));
        verify(mail).send();
    }

    @Test
    public void rejectedAddressDoesNotBlockOtherRecipients() throws Exception {
        Email rejected = mock(Email.class);
        Email accepted = mock(Email.class);
        doThrow(refusedAddress()).when(rejected).send();
        emailStatic.when(() -> Email.getEmail(TEMPLATE_FILE)).thenReturn(rejected, accepted);

        service.alertUsersOnTaskActivation(context, wfi, "submit_task",
                List.of(ePerson("test1@example.org;test2@example.org"), ePerson("admin@example.com")),
                "title");

        verify(rejected).addRecipient("test1@example.org");
        verify(accepted).addRecipient("admin@example.com");
        verify(accepted).addArgument("title");
        verify(accepted).send();
    }

    @Test
    public void rejectedAddressDoesNotBlockOtherCurationNotices() throws Exception {
        Collection collection = mock(Collection.class);
        when(wfi.getCollection()).thenReturn(collection);
        EPerson submitter = ePerson("submitter@example.org");
        when(wfi.getSubmitter()).thenReturn(submitter);
        Email rejected = mock(Email.class);
        Email accepted = mock(Email.class);
        doThrow(refusedAddress()).when(rejected).send();
        emailStatic.when(() -> Email.getEmail(TEMPLATE_FILE)).thenReturn(rejected, accepted);

        service.notifyOfCuration(context, wfi, List.of(ePerson("test1@example.org"), ePerson("admin@example.com")),
                "vscan", "reject", "message");

        verify(rejected).send();
        verify(accepted).addRecipient("admin@example.com");
        verify(accepted).send();
    }

    @Test
    public void ePersonWithoutAnAddressIsSkipped() throws Exception {
        Email mail = mock(Email.class);
        emailStatic.when(() -> Email.getEmail(TEMPLATE_FILE)).thenReturn(mail);

        service.alertUsersOnTaskActivation(context, wfi, "submit_task",
                List.of(ePerson(null), ePerson("admin@example.com")), "title");

        verify(mail).addRecipient("admin@example.com");
        verify(mail).send();
    }

    @Test
    public void unavailableMailServerIsTriedOnlyOnce() throws Exception {
        Email mail = mock(Email.class);
        doThrow(new MessagingException("Could not connect to SMTP host")).when(mail).send();
        emailStatic.when(() -> Email.getEmail(TEMPLATE_FILE)).thenReturn(mail);

        assertThrows(MessagingException.class, () -> service.alertUsersOnTaskActivation(context, wfi,
                "submit_task", List.of(ePerson("test1@example.org"), ePerson("admin@example.com")), "title"));
        verify(mail).send();
    }

    @Test
    public void failureIsReportedWhenNoRecipientWasNotified() throws Exception {
        Email rejected = mock(Email.class);
        doThrow(refusedAddress()).when(rejected).send();
        emailStatic.when(() -> Email.getEmail(TEMPLATE_FILE)).thenReturn(rejected);

        assertThrows(SendFailedException.class, () -> service.alertUsersOnTaskActivation(context, wfi,
                "submit_task", List.of(ePerson("test1@example.org;test2@example.org")), "title"));
    }
}
