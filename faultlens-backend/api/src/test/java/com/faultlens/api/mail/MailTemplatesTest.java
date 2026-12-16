package com.faultlens.api.mail;

import static org.assertj.core.api.Assertions.assertThat;

import com.faultlens.api.mail.MailTemplates.RenderedMail;
import org.junit.jupiter.api.Test;

class MailTemplatesTest {
    private final MailTemplates templates = new MailTemplates("https://app.faultlens.example///");

    @Test
    void rendersAllFiveTemplatesInTurkishAndEnglishWithFragmentLinks() {
        RenderedMail verifyTr = templates.verifyEmail("mahir", "tok-verify-1", "tr");
        assertThat(verifyTr.subject()).contains("doğrulayın");
        assertThat(verifyTr.html())
                .contains("lang=\"tr\"")
                .contains("https://app.faultlens.example/verify-email#token=tok-verify-1")
                .contains("role=\"presentation\"")
                .contains("prefers-color-scheme: dark")
                .doesNotContain("<img")
                .doesNotContain("<script");
        assertThat(verifyTr.text())
                .contains("Merhaba mahir")
                .contains("https://app.faultlens.example/verify-email#token=tok-verify-1")
                .doesNotContain("<html");

        RenderedMail verifyEn = templates.verifyEmail("mahir", "tok-verify-2", "en");
        assertThat(verifyEn.subject()).contains("Verify your e-mail");
        assertThat(verifyEn.html())
                .contains("lang=\"en\"")
                .contains("https://app.faultlens.example/verify-email#token=tok-verify-2");
        assertThat(verifyEn.text())
                .contains("Hi mahir")
                .contains("https://app.faultlens.example/verify-email#token=tok-verify-2");

        RenderedMail alreadyTr = templates.alreadyRegistered("mahir", "tr");
        assertThat(alreadyTr.subject()).contains("zaten bir hesap");
        assertThat(alreadyTr.html())
                .contains("https://app.faultlens.example/login")
                .contains("https://app.faultlens.example/forgot-password");
        assertThat(alreadyTr.text()).contains("https://app.faultlens.example/login");

        RenderedMail alreadyEn = templates.alreadyRegistered("mahir", "en");
        assertThat(alreadyEn.subject()).contains("already exists");
        assertThat(alreadyEn.html()).contains("https://app.faultlens.example/forgot-password");
        assertThat(alreadyEn.text()).contains("https://app.faultlens.example/forgot-password");

        RenderedMail resetTr = templates.resetPassword("mahir", "tok-reset-1", "tr");
        assertThat(resetTr.subject()).contains("sıfırlayın");
        assertThat(resetTr.html())
                .contains("https://app.faultlens.example/reset-password#token=tok-reset-1")
                .contains("30 dakika");
        assertThat(resetTr.text())
                .contains("https://app.faultlens.example/reset-password#token=tok-reset-1")
                .contains("30 dakika");

        RenderedMail resetEn = templates.resetPassword("mahir", "tok-reset-2", "en");
        assertThat(resetEn.subject()).contains("Reset your password");
        assertThat(resetEn.html())
                .contains("https://app.faultlens.example/reset-password#token=tok-reset-2")
                .contains("30 minutes");
        assertThat(resetEn.text())
                .contains("https://app.faultlens.example/reset-password#token=tok-reset-2")
                .contains("30 minutes");

        RenderedMail changedTr = templates.passwordChanged("mahir", "tr");
        assertThat(changedTr.subject()).contains("değiştirildi");
        assertThat(changedTr.html())
                .contains("https://app.faultlens.example/login")
                .contains("15 dakika");
        assertThat(changedTr.text())
                .contains("https://app.faultlens.example/login")
                .contains("15 dakika");

        RenderedMail changedEn = templates.passwordChanged("mahir", "en");
        assertThat(changedEn.subject()).contains("password was changed");
        assertThat(changedEn.html())
                .contains("https://app.faultlens.example/login")
                .contains("within 15 minutes");
        assertThat(changedEn.text())
                .contains("https://app.faultlens.example/login")
                .contains("within 15 minutes");

        RenderedMail confirmTr = templates.confirmEmail("mahir", "tok-confirm-1", "tr");
        assertThat(confirmTr.subject()).contains("doğrulayın");
        assertThat(confirmTr.html()).contains("https://app.faultlens.example/confirm-email#token=tok-confirm-1");
        assertThat(confirmTr.text()).contains("https://app.faultlens.example/confirm-email#token=tok-confirm-1");

        RenderedMail confirmEn = templates.confirmEmail("mahir", "tok-confirm-2", "en");
        assertThat(confirmEn.subject()).contains("Confirm your e-mail");
        assertThat(confirmEn.html()).contains("https://app.faultlens.example/confirm-email#token=tok-confirm-2");
        assertThat(confirmEn.text()).contains("https://app.faultlens.example/confirm-email#token=tok-confirm-2");

        RenderedMail emailChangedTr = templates.emailChanged("mahir", "n***@e***.com", "tr");
        assertThat(emailChangedTr.subject()).contains("E-posta adresiniz değiştirildi");
        assertThat(emailChangedTr.html()).contains("n***@e***.com");
        assertThat(emailChangedTr.text()).contains("n***@e***.com");

        RenderedMail emailChangedEn = templates.emailChanged("mahir", "n***@e***.com", "en");
        assertThat(emailChangedEn.subject()).contains("e-mail address was changed");
        assertThat(emailChangedEn.html()).contains("n***@e***.com");
        assertThat(emailChangedEn.text()).contains("n***@e***.com");

        RenderedMail emailRemovedEn = templates.emailChanged("mahir", null, "en");
        assertThat(emailRemovedEn.html()).contains("removed");
        assertThat(emailRemovedEn.text()).contains("removed");

        RenderedMail inviteTr = templates.invitation("Acme Corp", "alice", "tok-inv-1", "tr");
        assertThat(inviteTr.subject()).contains("Acme Corp");
        assertThat(inviteTr.html())
                .contains("Acme Corp")
                .contains("alice")
                .contains("https://app.faultlens.example/invite#token=tok-inv-1");
        assertThat(inviteTr.text())
                .contains("Acme Corp")
                .contains("https://app.faultlens.example/invite#token=tok-inv-1");

        RenderedMail inviteEn = templates.invitation("Acme Corp", "alice", "tok-inv-2", "en");
        assertThat(inviteEn.subject()).contains("Invitation to Acme Corp");
        assertThat(inviteEn.html())
                .contains("Acme Corp")
                .contains("alice")
                .contains("https://app.faultlens.example/invite#token=tok-inv-2");
        assertThat(inviteEn.text()).contains("https://app.faultlens.example/invite#token=tok-inv-2");
    }

    @Test
    void escapesHtmlInjectionInUserProvidedFieldsAndStripsSubjectNewlines() {
        String xssUser = "<script>alert('xss')</script><img src=x onerror=1>";
        String xssWorkspace = "<b>Acme</b> & \"Co\"\r\nBcc: evil@attacker.test";

        RenderedMail verify = templates.verifyEmail(xssUser, "tok-1", "en");
        assertThat(verify.html())
                .doesNotContain("<script>alert")
                .doesNotContain("<img src=x")
                .contains("&lt;script&gt;alert(&#39;xss&#39;)&lt;/script&gt;");

        RenderedMail reset = templates.resetPassword(xssUser, "tok-2", "tr");
        assertThat(reset.html())
                .doesNotContain("<script>alert")
                .contains("&lt;script&gt;alert(&#39;xss&#39;)&lt;/script&gt;");

        RenderedMail changed = templates.passwordChanged(xssUser, "en");
        assertThat(changed.html())
                .doesNotContain("<script>alert")
                .contains("&lt;script&gt;alert(&#39;xss&#39;)&lt;/script&gt;");

        RenderedMail already = templates.alreadyRegistered(xssUser, "tr");
        assertThat(already.html())
                .doesNotContain("<script>alert")
                .contains("&lt;script&gt;alert(&#39;xss&#39;)&lt;/script&gt;");

        RenderedMail invite = templates.invitation(xssWorkspace, xssUser, "tok-3", "en");
        assertThat(invite.html())
                .doesNotContain("<b>Acme</b>")
                .doesNotContain("<script>alert")
                .contains("&lt;b&gt;Acme&lt;/b&gt; &amp; &quot;Co&quot;");
        assertThat(invite.subject())
                .doesNotContain("\r")
                .doesNotContain("\n");

        RenderedMail confirm = templates.confirmEmail(xssUser, "tok-4", "en");
        assertThat(confirm.html())
                .doesNotContain("<script>alert")
                .contains("&lt;script&gt;alert(&#39;xss&#39;)&lt;/script&gt;");

        RenderedMail emailChanged = templates.emailChanged(xssUser, "<b>n***@e***.com</b>", "en");
        assertThat(emailChanged.html())
                .doesNotContain("<script>alert")
                .doesNotContain("<b>n***")
                .contains("&lt;b&gt;n***@e***.com&lt;/b&gt;");
    }

    @Test
    void unknownOrTraversalLocaleFallsBackSafelyToTurkish() {
        RenderedMail rendered = templates.resetPassword("mahir", "tok-1", "../../etc/passwd");
        assertThat(rendered.html()).contains("lang=\"tr\"");
        assertThat(rendered.subject()).contains("sıfırlayın");
    }
}
