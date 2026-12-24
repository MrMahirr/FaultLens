package com.faultlens.api.notification;

import com.faultlens.common.text.LocalizedText;
import java.time.Instant;

/**
 * One alarm announcement, independent of the channel that carries it.
 *
 * <p>Both languages travel with it; each channel picks the one of its reader.
 *
 * @param title    short headline (e-mail subject, Slack first line)
 * @param message  body text; plain text, never trusted as markup (it can contain log content)
 * @param severity severity name, or {@code null} when not known
 * @param at       when the alarm was raised
 */
public record Notification(LocalizedText title, LocalizedText message, String severity, Instant at) {
    public static Notification of(LocalizedText title, LocalizedText message) {
        return new Notification(title, message, null, Instant.now());
    }

    /** The same announcement, with the project as the first line of the text. */
    public Notification inProject(String projectName) {
        return new Notification(title, new LocalizedText(
                "Proje: " + projectName + "\n" + message.tr(),
                "Project: " + projectName + "\n" + message.english()), severity, at);
    }
}
