/**
 * The contents of this file are subject to the license and copyright
 * detailed in the LICENSE and NOTICE files at the root of the source
 * tree and available online at
 *
 * http://www.dspace.org/license/
 */
package org.dspace.matomo.client;

import static org.junit.Assert.assertEquals;

import java.io.IOException;
import java.util.ArrayList;
import java.util.List;

import org.apache.http.StatusLine;
import org.apache.http.client.methods.CloseableHttpResponse;
import org.apache.http.client.methods.HttpPost;
import org.apache.http.entity.StringEntity;
import org.apache.http.impl.client.CloseableHttpClient;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.core.LogEvent;
import org.apache.logging.log4j.core.Logger;
import org.apache.logging.log4j.core.appender.AbstractAppender;
import org.apache.logging.log4j.core.config.Property;
import org.dspace.AbstractUnitTest;
import org.dspace.matomo.exception.MatomoClientException;
import org.dspace.matomo.model.MatomoRequestDetails;
import org.junit.Before;
import org.junit.Test;
import org.mockito.Mock;
import org.mockito.Mockito;

/**
 * Test for MatomoClientImplTest
 *
 * @author Vincenzo Mecca (vins01-4science - vincenzo.mecca at 4science.com)
 */
public class MatomoClientImplTest extends AbstractUnitTest {

    @Mock
    CloseableHttpClient httpClient;

    @Mock
    CloseableHttpResponse response;

    @Mock
    MatomoRequestBuilder builder;

    @Mock
    MatomoResponseReader reader;

    MatomoClientImpl matomoClient;

    @Before
    public void setUp() throws Exception {
        matomoClient = new MatomoClientImpl("testURL", "custom-token", builder, reader, httpClient);
    }

    @Test
    public void testNullRequest() {
        this.matomoClient.sendDetails((List<MatomoRequestDetails>) null);
        Mockito.verifyNoInteractions(httpClient);
        Mockito.verifyNoInteractions(builder);

        this.matomoClient.sendDetails();
        Mockito.verifyNoInteractions(httpClient);
        Mockito.verifyNoInteractions(builder);
    }

    @Test
    public void testEmptyRequest() {
        this.matomoClient.sendDetails(List.of());
        Mockito.verifyNoInteractions(httpClient);
        Mockito.verifyNoInteractions(builder);

        this.matomoClient.sendDetails();
        Mockito.verifyNoInteractions(httpClient);
        Mockito.verifyNoInteractions(builder);
    }


    @Test
    public void testSingleRequest() throws IOException {

        MatomoRequestDetails details =
            new MatomoRequestDetails()
                .addParameter("test1", "value1")
                .addParameter("test2", "value2")
                .addParameter("test3", "value3");

        String json =
            "{\"auth_token\": \"custom-token\", \"requests\": [\"?test1=value1&test2=value2&test3=value3\"]}";
        String jsonResponse =
            "{\"status\": \"success\", \"tracked\": 1, \"invalid\": 0, \"invalid_indices\": []}";
        Mockito.when(builder.buildJSON(Mockito.any())).thenReturn(json);
        StatusLine mock = Mockito.mock(StatusLine.class);
        Mockito.when(mock.getStatusCode()).thenReturn(200);
        Mockito.when(response.getStatusLine()).thenReturn(mock);
        Mockito.when(response.getEntity()).thenReturn(new StringEntity(jsonResponse));
        Mockito.when(reader.fromJSON(jsonResponse))
               .thenReturn(new MatomoResponse("success", 1, 0, null));
        Mockito.when(this.httpClient.execute(Mockito.any(HttpPost.class))).thenReturn(response);

        this.matomoClient.sendDetails(List.of(details));
        Mockito.verify(this.httpClient, Mockito.times(1)).execute(Mockito.any(HttpPost.class));

        this.matomoClient.sendDetails(details);
        Mockito.verify(this.httpClient, Mockito.times(2)).execute(Mockito.any(HttpPost.class));
    }

    @Test(expected = MatomoClientException.class)
    public void testFailSingleRequest() throws IOException {

        MatomoRequestDetails details =
            new MatomoRequestDetails()
                .addParameter("test1", "value1")
                .addParameter("test2", "value2")
                .addParameter("test3", "value3");

        String json =
            "{'auth_token': 'custom-token', 'requests': ['?test1=value1&test2=value2&test3=value3']}";
        StatusLine statusLine = Mockito.mock(StatusLine.class);
        Mockito.when(builder.buildJSON(Mockito.any())).thenReturn(json);
        Mockito.when(statusLine.getStatusCode()).thenReturn(500);
        Mockito.when(response.getStatusLine()).thenReturn(statusLine);
        Mockito.when(this.httpClient.execute(Mockito.any(HttpPost.class))).thenReturn(response);

        this.matomoClient.sendDetails(List.of(details));
    }


    @Test(expected = MatomoClientException.class)
    public void testExceptionRequest() throws IOException {

        MatomoRequestDetails details =
            new MatomoRequestDetails()
                .addParameter("test1", "value1")
                .addParameter("test2", "value2")
                .addParameter("test3", "value3");

        String json =
            "{'auth_token': 'custom-token', 'requests': ['?test1=value1&test2=value2&test3=value3']}";
        Mockito.when(builder.buildJSON(Mockito.any())).thenReturn(json);
        Mockito.doThrow(IOException.class)
               .when(this.httpClient)
               .execute(Mockito.any(HttpPost.class));
        this.matomoClient.sendDetails(List.of(details));
    }

    @Test
    public void testErrorMessageOfRefusedRequest() throws IOException {
        Mockito.when(builder.buildJSON(Mockito.any()))
               .thenReturn("{'token_auth': 'custom-token', 'requests': ['?a=b']}");
        StatusLine statusLine = Mockito.mock(StatusLine.class);
        Mockito.when(statusLine.getStatusCode()).thenReturn(200);
        Mockito.when(response.getStatusLine()).thenReturn(statusLine);
        Mockito.when(response.getEntity()).thenReturn(new StringEntity("refused"));
        Mockito.when(httpClient.execute(Mockito.any(HttpPost.class))).thenReturn(response);

        List<String> lines = new ArrayList<>();
        AbstractAppender appender = new AbstractAppender("test", null, null, true, Property.EMPTY_ARRAY) {
            @Override
            public void append(LogEvent event) {
                lines.add(event.getMessage().getFormattedMessage());
            }
        };
        appender.start();
        Logger logger = (Logger) LogManager.getLogger(MatomoClientImpl.class);
        logger.addAppender(appender);
        try {
            matomoClient.sendDetails(new MatomoRequestDetails().addParameter("a", "b"));
        } finally {
            logger.removeAppender(appender);
        }

        assertEquals(List.of("Unable to track requestBody: {'token_auth': '***', 'requests': ['?a=b']}, "
                                 + "response was: refused"), lines);
    }
}