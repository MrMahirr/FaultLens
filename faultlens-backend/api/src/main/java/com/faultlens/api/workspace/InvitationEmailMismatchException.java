package com.faultlens.api.workspace;

import com.faultlens.common.exception.ConflictException;
import lombok.Getter;

/** The signed-in account is not the invited one; names the invited address masked ({@code a***@acme.com}). */
@Getter
public class InvitationEmailMismatchException extends ConflictException {
    private final String maskedEmail;

    public InvitationEmailMismatchException(String maskedEmail) {
        super("The invitation was sent to " + maskedEmail + "; sign in with the account of that address",
                "INVITATION_EMAIL_MISMATCH");
        this.maskedEmail = maskedEmail;
    }
}
