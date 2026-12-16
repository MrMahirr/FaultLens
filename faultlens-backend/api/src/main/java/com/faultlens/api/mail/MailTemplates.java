package com.faultlens.api.mail;

import java.nio.charset.StandardCharsets;
import java.util.Locale;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;
import org.thymeleaf.context.Context;
import org.thymeleaf.spring6.SpringTemplateEngine;
import org.thymeleaf.templatemode.TemplateMode;
import org.thymeleaf.templateresolver.ClassLoaderTemplateResolver;

/**
 * Renders localized ({@code tr} / {@code en}) HTML + plain-text account lifecycle e-mails using
 * Thymeleaf templates under {@code classpath:/mail/} (P11 / 14).
 *
 * <p>Uses a dedicated {@link TemplateEngine} completely isolated from Spring MVC. Every template
 * uses {@code th:text} / {@code th:href} (never {@code th:utext}) so user-supplied values such as
 * usernames and workspace names are always HTML-escaped. Subjects strip CR/LF characters to
 * prevent header injection.
 */
@Component
public class MailTemplates {
    private static final String DEFAULT_APP_URL = "http://localhost:3000";

    private final SpringTemplateEngine htmlEngine;
    private final String appUrl;

    public record RenderedMail(String subject, String html, String text) {
    }

    public MailTemplates(
            @Value("${faultlens.notifications.app-url:" + DEFAULT_APP_URL + "}") String appUrl) {
        this.appUrl = normalizeBaseUrl(appUrl);
        this.htmlEngine = buildHtmlEngine();
    }

    public RenderedMail verifyEmail(String username, String token, String locale) {
        String lang = normalizeLocale(locale);
        String safeUser = safeText(username);
        String link = appUrl + "/verify-email#token=" + safeText(token);

        Context ctx = context(lang);
        ctx.setVariable("username", safeUser);
        ctx.setVariable("link", link);

        String html = htmlEngine.process("verify-email_" + lang, ctx);
        if ("en".equals(lang)) {
            String subject = "FaultLens — Verify your e-mail address";
            String text = """
                    Hi %s,

                    Click the link below to activate your FaultLens account and create your workspace.
                    You will be asked to enter the password you chose at registration.

                    %s

                    This link is single-use and valid for 24 hours.
                    If you did not create this account, you can safely ignore this e-mail.
                    """.formatted(safeUser, link);
            return new RenderedMail(subject, html, text);
        }
        String subject = "FaultLens — E-posta adresinizi doğrulayın";
        String text = """
                Merhaba %s,

                FaultLens hesabınızı etkinleştirmek ve çalışma alanınızı oluşturmak için aşağıdaki bağlantıyı açın.
                Doğrulama sırasında kayıt olurken belirlediğiniz şifre istenecektir.

                %s

                Bu bağlantı tek kullanımlıktır ve 24 saat boyunca geçerlidir.
                Bu hesabı siz oluşturmadıysanız bu e-postayı yok sayabilirsiniz.
                """.formatted(safeUser, link);
        return new RenderedMail(subject, html, text);
    }

    public RenderedMail alreadyRegistered(String username, String locale) {
        String lang = normalizeLocale(locale);
        String safeUser = safeText(username);
        String loginLink = appUrl + "/login";
        String forgotLink = appUrl + "/forgot-password";

        Context ctx = context(lang);
        ctx.setVariable("username", safeUser);
        ctx.setVariable("loginLink", loginLink);
        ctx.setVariable("forgotLink", forgotLink);

        String html = htmlEngine.process("already-registered_" + lang, ctx);
        if ("en".equals(lang)) {
            String subject = "FaultLens — An account already exists for this e-mail";
            String text = """
                    Hi %s,

                    Someone tried to register a new FaultLens account using your e-mail address.
                    Because this address is already associated with your account, no new account was created.

                    Sign in: %s
                    Reset password: %s

                    If you did not make this attempt, no action is required.
                    """.formatted(safeUser, loginLink, forgotLink);
            return new RenderedMail(subject, html, text);
        }
        String subject = "FaultLens — Bu e-posta ile zaten bir hesap var";
        String text = """
                Merhaba %s,

                E-posta adresinizle yeni bir FaultLens hesabı oluşturma denemesi yapıldı.
                Bu adres zaten mevcut hesabınıza bağlı olduğundan yeni bir hesap oluşturulmadı.

                Giriş yap: %s
                Şifremi unuttum: %s

                Bu denemeyi siz yapmadıysanız herhangi bir işlem yapmanız gerekmez.
                """.formatted(safeUser, loginLink, forgotLink);
        return new RenderedMail(subject, html, text);
    }

    public RenderedMail resetPassword(String username, String token, String locale) {
        String lang = normalizeLocale(locale);
        String safeUser = safeText(username);
        String link = appUrl + "/reset-password#token=" + safeText(token);

        Context ctx = context(lang);
        ctx.setVariable("username", safeUser);
        ctx.setVariable("link", link);

        String html = htmlEngine.process("reset-password_" + lang, ctx);
        if ("en".equals(lang)) {
            String subject = "FaultLens — Reset your password";
            String text = """
                    Hi %s,

                    We received a request to reset the password for your FaultLens account.
                    Open the link below to choose a new password. Once updated, existing sessions on other devices will be signed out within 15 minutes.

                    %s

                    This link is single-use and valid for 30 minutes.
                    If you did not request a password reset, you can safely ignore this e-mail.
                    """.formatted(safeUser, link);
            return new RenderedMail(subject, html, text);
        }
        String subject = "FaultLens — Şifrenizi sıfırlayın";
        String text = """
                Merhaba %s,

                FaultLens hesabınız için şifre sıfırlama talebi aldık.
                Yeni bir şifre belirlemek için aşağıdaki bağlantıyı açın. Şifreniz değiştirildiğinde diğer cihazlardaki mevcut oturumlarınız en geç 15 dakika içinde sonlandırılır.

                %s

                Bu bağlantı tek kullanımlıktır ve 30 dakika boyunca geçerlidir.
                Bu talebi siz yapmadıysanız bu e-postayı yok sayabilirsiniz.
                """.formatted(safeUser, link);
        return new RenderedMail(subject, html, text);
    }

    public RenderedMail passwordChanged(String username, String locale) {
        String lang = normalizeLocale(locale);
        String safeUser = safeText(username);
        String loginLink = appUrl + "/login";

        Context ctx = context(lang);
        ctx.setVariable("username", safeUser);
        ctx.setVariable("loginLink", loginLink);

        String html = htmlEngine.process("password-changed_" + lang, ctx);
        if ("en".equals(lang)) {
            String subject = "FaultLens — Your password was changed";
            String text = """
                    Hi %s,

                    The password for your FaultLens account has been updated.
                    For your security, existing sessions on other devices have been revoked and will be signed out within 15 minutes.

                    Sign in: %s

                    If you did not make this change, reset your password immediately and contact your workspace administrator.
                    """.formatted(safeUser, loginLink);
            return new RenderedMail(subject, html, text);
        }
        String subject = "FaultLens — Şifreniz değiştirildi";
        String text = """
                Merhaba %s,

                FaultLens hesabınızın şifresi başarıyla güncellendi.
                Güvenliğiniz için diğer cihazlardaki mevcut oturumlarınız iptal edildi ve en geç 15 dakika içinde sonlandırılacaktır.

                Giriş yap: %s

                Bu değişikliği siz yapmadıysanız hemen şifrenizi yeniden sıfırlayın ve çalışma alanı yöneticinizle iletişime geçin.
                """.formatted(safeUser, loginLink);
        return new RenderedMail(subject, html, text);
    }

    public RenderedMail invitation(String workspaceName, String inviterUsername, String token, String locale) {
        String lang = normalizeLocale(locale);
        String safeWorkspace = safeText(workspaceName);
        String safeInviter = safeText(inviterUsername);
        String link = appUrl + "/invite#token=" + safeText(token);

        Context ctx = context(lang);
        ctx.setVariable("workspaceName", safeWorkspace);
        ctx.setVariable("inviterUsername", safeInviter);
        ctx.setVariable("link", link);

        String html = htmlEngine.process("invitation_" + lang, ctx);
        if ("en".equals(lang)) {
            String subject = oneLine("FaultLens — Invitation to " + safeWorkspace);
            String text = """
                    %s invited you to join the %s workspace on FaultLens.

                    Accept invitation:
                    %s

                    This invitation link is valid for 7 days.
                    If you were not expecting this invitation, you can safely ignore this e-mail.
                    """.formatted(safeInviter, safeWorkspace, link);
            return new RenderedMail(subject, html, text);
        }
        String subject = oneLine("FaultLens — " + safeWorkspace + " çalışma alanına davet");
        String text = """
                %s sizi FaultLens üzerinde %s çalışma alanına davet etti.

                Daveti kabul et:
                %s

                Bu davet bağlantısı 7 gün boyunca geçerlidir.
                Bu daveti beklemiyorsanız bu e-postayı yok sayabilirsiniz.
                """.formatted(safeInviter, safeWorkspace, link);
        return new RenderedMail(subject, html, text);
    }

    public RenderedMail confirmEmail(String username, String token, String locale) {
        String lang = normalizeLocale(locale);
        String safeUser = safeText(username);
        String link = appUrl + "/confirm-email#token=" + safeText(token);

        Context ctx = context(lang);
        ctx.setVariable("username", safeUser);
        ctx.setVariable("link", link);

        String html = htmlEngine.process("confirm-email_" + lang, ctx);
        if ("en".equals(lang)) {
            String subject = "FaultLens — Confirm your e-mail address";
            String text = """
                    Hi %s,

                    Open the link below to confirm that this e-mail address belongs to your FaultLens account.
                    Confirming your address enables self-service password reset.

                    %s

                    This link is single-use and valid for 24 hours.
                    If you did not request this e-mail, you can safely ignore it.
                    """.formatted(safeUser, link);
            return new RenderedMail(subject, html, text);
        }
        String subject = "FaultLens — E-posta adresinizi doğrulayın";
        String text = """
                Merhaba %s,

                Bu e-posta adresinin FaultLens hesabınıza ait olduğunu onaylamak için aşağıdaki bağlantıyı açın.
                Adresinizi doğruladığınızda şifre sıfırlama bağlantıları bu adrese gönderilebilir.

                %s

                Bu bağlantı tek kullanımlıktır ve 24 saat boyunca geçerlidir.
                Bu talebi siz yapmadıysanız bu e-postayı yok sayabilirsiniz.
                """.formatted(safeUser, link);
        return new RenderedMail(subject, html, text);
    }

    public RenderedMail emailChanged(String username, String maskedNewEmail, String locale) {
        String lang = normalizeLocale(locale);
        String safeUser = safeText(username);
        boolean hasNewEmail = maskedNewEmail != null && !maskedNewEmail.isBlank();
        String safeNewEmail = hasNewEmail ? maskedNewEmail : "";

        Context ctx = context(lang);
        ctx.setVariable("username", safeUser);
        ctx.setVariable("hasNewEmail", hasNewEmail);
        ctx.setVariable("maskedNewEmail", safeNewEmail);

        String html = htmlEngine.process("email-changed_" + lang, ctx);
        if ("en".equals(lang)) {
            String subject = "FaultLens — Your e-mail address was changed";
            String detail = hasNewEmail
                    ? "The e-mail address for your FaultLens account was changed to " + safeNewEmail + "."
                    : "The e-mail address was removed from your FaultLens account.";
            String text = """
                    Hi %s,

                    %s
                    Any pending password reset links were invalidated.

                    If this wasn't you, contact your administrator immediately to secure your account.
                    """.formatted(safeUser, detail);
            return new RenderedMail(subject, html, text);
        }
        String subject = "FaultLens — E-posta adresiniz değiştirildi";
        String detail = hasNewEmail
                ? "FaultLens hesabınızın e-posta adresi " + safeNewEmail + " olarak değiştirildi."
                : "FaultLens hesabınızdaki e-posta adresi kaldırıldı.";
        String text = """
                Merhaba %s,

                %s
                Bekleyen şifre sıfırlama bağlantıları geçersiz kılındı.

                Bu değişikliği siz yapmadıysanız hesabınızı güvence altına almak için derhal yöneticinizle iletişime geçin.
                """.formatted(safeUser, detail);
        return new RenderedMail(subject, html, text);
    }

    /** Whitelists supported locales so raw input can never traverse template paths. */
    static String normalizeLocale(String locale) {
        if (locale != null && "en".equalsIgnoreCase(locale.trim())) {
            return "en";
        }
        return "tr";
    }

    /** Strips CR/LF to prevent SMTP header injection in subjects. */
    static String oneLine(String value) {
        return value == null ? "" : value.replaceAll("[\\r\\n]+", " ").strip();
    }

    private static String safeText(String value) {
        return value == null ? "" : value;
    }

    private static String normalizeBaseUrl(String raw) {
        if (raw == null || raw.isBlank()) {
            return DEFAULT_APP_URL;
        }
        return raw.trim().replaceAll("/+$", "");
    }

    private static Context context(String lang) {
        return new Context(Locale.forLanguageTag(lang));
    }

    private static SpringTemplateEngine buildHtmlEngine() {
        ClassLoaderTemplateResolver resolver = new ClassLoaderTemplateResolver();
        resolver.setPrefix("mail/");
        resolver.setSuffix(".html");
        resolver.setTemplateMode(TemplateMode.HTML);
        resolver.setCharacterEncoding(StandardCharsets.UTF_8.name());
        resolver.setCacheable(true);
        SpringTemplateEngine engine = new SpringTemplateEngine();
        engine.setTemplateResolver(resolver);
        return engine;
    }
}
