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

        RenderedMail emailChangeTr = templates.emailChange("mahir", "tok-echg-1", "tr");
        assertThat(emailChangeTr.subject()).contains("Yeni e-posta");
        assertThat(emailChangeTr.html())
                .contains("lang=\"tr\"")
                .contains("https://app.faultlens.example/confirm-email-change#token=tok-echg-1");
        assertThat(emailChangeTr.text()).contains("https://app.faultlens.example/confirm-email-change#token=tok-echg-1");

        RenderedMail emailChangeEn = templates.emailChange("mahir", "tok-echg-2", "en");
        assertThat(emailChangeEn.subject()).contains("Confirm your new e-mail");
        assertThat(emailChangeEn.html())
                .contains("lang=\"en\"")
                .contains("https://app.faultlens.example/confirm-email-change#token=tok-echg-2");
        assertThat(emailChangeEn.text()).contains("https://app.faultlens.example/confirm-email-change#token=tok-echg-2");

        RenderedMail emailChangeReqTr = templates.emailChangeRequested("mahir", "n***@e***.com", "tok-cxl-1", "tr");
        assertThat(emailChangeReqTr.subject()).contains("E-posta değişikliği talep edildi");
        assertThat(emailChangeReqTr.html()).contains("n***@e***.com")
                .contains("https://app.faultlens.example/cancel-email-change#token=tok-cxl-1");
        assertThat(emailChangeReqTr.text()).contains("n***@e***.com")
                .contains("https://app.faultlens.example/cancel-email-change#token=tok-cxl-1");

        RenderedMail emailChangeReqEn = templates.emailChangeRequested("mahir", "n***@e***.com", "tok-cxl-2", "en");
        assertThat(emailChangeReqEn.subject()).contains("change requested");
        assertThat(emailChangeReqEn.html()).contains("n***@e***.com")
                .contains("https://app.faultlens.example/cancel-email-change#token=tok-cxl-2");
        assertThat(emailChangeReqEn.text()).contains("n***@e***.com")
                .contains("https://app.faultlens.example/cancel-email-change#token=tok-cxl-2");

        RenderedMail setPassTr = templates.setPassword("mahir", "tok-set-1", "tr");
        assertThat(setPassTr.subject()).contains("Şifrenizi belirleyin");
        assertThat(setPassTr.html()).contains("https://app.faultlens.example/reset-password#token=tok-set-1");
        assertThat(setPassTr.text()).contains("https://app.faultlens.example/reset-password#token=tok-set-1");

        RenderedMail setPassEn = templates.setPassword("mahir", "tok-set-2", "en");
        assertThat(setPassEn.subject()).contains("Set your password");
        assertThat(setPassEn.html()).contains("https://app.faultlens.example/reset-password#token=tok-set-2");
        assertThat(setPassEn.text()).contains("https://app.faultlens.example/reset-password#token=tok-set-2");

        RenderedMail deleteTr = templates.accountDelete("mahir", "tok-del-1", "tr");
        assertThat(deleteTr.subject()).contains("Hesap silme");
        assertThat(deleteTr.html()).contains("https://app.faultlens.example/confirm-account-deletion#token=tok-del-1");
        assertThat(deleteTr.text()).contains("https://app.faultlens.example/confirm-account-deletion#token=tok-del-1");

        RenderedMail deleteEn = templates.accountDelete("mahir", "tok-del-2", "en");
        assertThat(deleteEn.subject()).contains("Confirm account deletion");
        assertThat(deleteEn.html()).contains("https://app.faultlens.example/confirm-account-deletion#token=tok-del-2");
        assertThat(deleteEn.text()).contains("https://app.faultlens.example/confirm-account-deletion#token=tok-del-2");

        RenderedMail deletedTr = templates.accountDeleted("mahir", "tr");
        assertThat(deletedTr.subject()).contains("Hesabınız silindi");
        assertThat(deletedTr.html()).contains("mahir");
        assertThat(deletedTr.text()).contains("mahir");

        RenderedMail deletedEn = templates.accountDeleted("mahir", "en");
        assertThat(deletedEn.subject()).contains("account was deleted");
        assertThat(deletedEn.html()).contains("mahir");
        assertThat(deletedEn.text()).contains("mahir");

        RenderedMail linkedTr = templates.googleAccountLinked("mahir", "g***@g***.com", "tr");
        assertThat(linkedTr.subject()).contains("Google hesabı bağlandı");
        assertThat(linkedTr.html())
                .contains("lang=\"tr\"")
                .contains("mahir")
                .contains("g***@g***.com")
                .doesNotContain("<img")
                .doesNotContain("<script");
        assertThat(linkedTr.text())
                .contains("Merhaba mahir")
                .contains("g***@g***.com")
                .contains("şifrenizi");

        RenderedMail linkedEn = templates.googleAccountLinked("mahir", "g***@g***.com", "en");
        assertThat(linkedEn.subject()).contains("Google account was linked");
        assertThat(linkedEn.html())
                .contains("lang=\"en\"")
                .contains("mahir")
                .contains("g***@g***.com");
        assertThat(linkedEn.text())
                .contains("Hi mahir")
                .contains("g***@g***.com")
                .contains("password");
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

        RenderedMail emailChange = templates.emailChange(xssUser, "tok-5", "en");
        assertThat(emailChange.html())
                .doesNotContain("<script>alert")
                .contains("&lt;script&gt;alert(&#39;xss&#39;)&lt;/script&gt;");

        RenderedMail emailChangeReq = templates.emailChangeRequested(xssUser, "<b>n***@e***.com</b>", "tok-8", "en");
        assertThat(emailChangeReq.html())
                .doesNotContain("<script>alert")
                .doesNotContain("<b>n***");

        RenderedMail setPass = templates.setPassword(xssUser, "tok-6", "tr");
        assertThat(setPass.html()).doesNotContain("<script>alert");

        RenderedMail acctDelete = templates.accountDelete(xssUser, "tok-7", "en");
        assertThat(acctDelete.html()).doesNotContain("<script>alert");

        RenderedMail acctDeleted = templates.accountDeleted(xssUser, "tr");
        assertThat(acctDeleted.html()).doesNotContain("<script>alert");

        RenderedMail linked = templates.googleAccountLinked(xssUser, "<b>g***@g***.com</b>", "en");
        assertThat(linked.html())
                .doesNotContain("<script>alert")
                .doesNotContain("<b>g***")
                .contains("&lt;b&gt;g***@g***.com&lt;/b&gt;");
    }

    @Test
    void unknownOrTraversalLocaleFallsBackSafelyToTurkish() {
        RenderedMail rendered = templates.resetPassword("mahir", "tok-1", "../../etc/passwd");
        assertThat(rendered.html()).contains("lang=\"tr\"");
        assertThat(rendered.subject()).contains("sıfırlayın");
    }

    @Test
    void quotaNoticesNameTheWorkspaceTheNumbersAndWhatStopsInBothLanguages() {
        var warning = new AccountMailEvent.QuotaFigures(80, 80_000, 100_000);
        var full = new AccountMailEvent.QuotaFigures(100, 1_000_000, 1_000_000);

        RenderedMail warnEn = templates.quotaNotice("<b>Acme</b>\r\nBcc: x", warning, "en");
        assertThat(warnEn.subject()).contains("80 %").doesNotContain("\r").doesNotContain("\n");
        assertThat(warnEn.text()).contains("80,000 of 100,000").contains("00:00 UTC");
        assertThat(warnEn.html()).contains("&lt;b&gt;Acme&lt;/b&gt;").doesNotContain("<b>Acme</b>")
                .contains("80,000").contains("100,000").contains("00:00 UTC");

        RenderedMail fullTr = templates.quotaNotice("Acme", full, "tr");
        assertThat(fullTr.subject()).contains("doldurdu");
        assertThat(fullTr.text()).contains("1.000.000 / 1.000.000").contains("reddedilir").contains("duraklatılır");
        assertThat(fullTr.html()).contains("1.000.000").contains("reddedilir");

        RenderedMail fullEn = templates.quotaNotice("Acme", full, "en");
        assertThat(fullEn.text()).contains("refused").contains("paused");
        assertThat(templates.quotaNotice("Acme", warning, "tr").subject()).contains("%80");
    }
}
