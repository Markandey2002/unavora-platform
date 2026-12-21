package com.unavora.notifications.internal.email;

import com.unavora.notifications.api.EmailProvider;
import com.unavora.notifications.api.ProviderException;
import java.net.URI;
import java.time.Duration;
import software.amazon.awssdk.auth.credentials.AwsCredentialsProvider;
import software.amazon.awssdk.core.exception.SdkClientException;
import software.amazon.awssdk.http.urlconnection.UrlConnectionHttpClient;
import software.amazon.awssdk.regions.Region;
import software.amazon.awssdk.services.sesv2.SesV2Client;
import software.amazon.awssdk.services.sesv2.SesV2ClientBuilder;
import software.amazon.awssdk.services.sesv2.model.AccountSuspendedException;
import software.amazon.awssdk.services.sesv2.model.Body;
import software.amazon.awssdk.services.sesv2.model.Content;
import software.amazon.awssdk.services.sesv2.model.Destination;
import software.amazon.awssdk.services.sesv2.model.EmailContent;
import software.amazon.awssdk.services.sesv2.model.LimitExceededException;
import software.amazon.awssdk.services.sesv2.model.MailFromDomainNotVerifiedException;
import software.amazon.awssdk.services.sesv2.model.Message;
import software.amazon.awssdk.services.sesv2.model.MessageRejectedException;
import software.amazon.awssdk.services.sesv2.model.MessageTag;
import software.amazon.awssdk.services.sesv2.model.SendEmailRequest;
import software.amazon.awssdk.services.sesv2.model.SendingPausedException;
import software.amazon.awssdk.services.sesv2.model.SesV2Exception;
import software.amazon.awssdk.services.sesv2.model.TooManyRequestsException;

/**
 * Amazon SES v2 (SendEmail, simple content: subject + HTML + plain text). Region ap-south-1 (Mumbai) by default.
 *
 * Credentials come only from the AWS default chain (instance/task role, or environment variables on a server) — never
 * from application configuration or the database. The IAM policy needs nothing but {@code ses:SendEmail} on the
 * domain identity and configuration set (docs/COMMUNICATION_IMPLEMENTATION_REPORT.md §live activation).
 *
 * "Accepted" here means SES queued the message; delivery, bounces and complaints arrive later through the
 * configuration set → SNS → {@code /webhooks/ses}.
 */
public class SesEmailProvider implements EmailProvider {
    private final SesV2Client ses;
    private final String from;
    private final String replyTo;
    private final String configurationSet;

    public SesEmailProvider(String region, String endpointOverride, AwsCredentialsProvider credentials, Duration timeout,
                            String from, String replyTo, String configurationSet) {
        SesV2ClientBuilder b = SesV2Client.builder()
                .region(Region.of(region))
                .credentialsProvider(credentials)
                .httpClientBuilder(UrlConnectionHttpClient.builder().connectionTimeout(timeout).socketTimeout(timeout))
                .overrideConfiguration(c -> c.apiCallTimeout(timeout.multipliedBy(2)));
        if (endpointOverride != null && !endpointOverride.isBlank()) b.endpointOverride(URI.create(endpointOverride));   // tests only
        this.ses = b.build();
        this.from = from;
        this.replyTo = replyTo;
        this.configurationSet = configurationSet;
    }

    @Override
    public Accepted send(Email email) {
        SendEmailRequest.Builder req = SendEmailRequest.builder()
                .fromEmailAddress(from)
                .destination(Destination.builder().toAddresses(email.to()).build())
                .content(EmailContent.builder().simple(Message.builder()
                        .subject(utf8(email.subject()))
                        .body(Body.builder().html(utf8(email.html())).text(utf8(email.text())).build())
                        .build()).build())
                .emailTags(MessageTag.builder().name("unavora_ref").value(email.messageRef()).build());
        if (replyTo != null && !replyTo.isBlank()) req.replyToAddresses(replyTo);
        if (configurationSet != null && !configurationSet.isBlank()) req.configurationSetName(configurationSet);
        try {
            return new Accepted("ses", ses.sendEmail(req.build()).messageId());
        } catch (TooManyRequestsException | LimitExceededException e) {
            throw new ProviderException("throttled", true, "SES throttled the request", e);
        } catch (MessageRejectedException e) {
            throw new ProviderException("rejected", false, "SES rejected the message", e);
        } catch (MailFromDomainNotVerifiedException e) {
            throw new ProviderException("sender_not_verified", false, "SES sender identity is not verified", e);
        } catch (AccountSuspendedException | SendingPausedException e) {
            throw new ProviderException("sending_paused", true, "SES sending is paused for this account", e);
        } catch (SesV2Exception e) {
            int status = e.statusCode();
            throw status >= 500 || status == 429
                    ? new ProviderException("provider_error", true, "SES error " + status, e)
                    : new ProviderException("bad_request", false, "SES refused the request (" + status + ")", e);
        } catch (SdkClientException e) {
            throw new ProviderException("timeout", true, "SES not reachable", e);
        }
    }

    private static Content utf8(String s) { return Content.builder().data(s).charset("UTF-8").build(); }

    @Override public String name() { return "ses"; }
}
