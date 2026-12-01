package com.livingdocs.identity.dto.request;

import com.livingdocs.identity.model.EmailNormalization;
import jakarta.validation.constraints.Email;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import lombok.Getter;
import lombok.Setter;

@Getter
@Setter
public class InviteTenantMemberRequest {
    @NotBlank @Email @Size(max = 320)
    private String email;

    public void setEmail(String email) {
        this.email = EmailNormalization.trimOuterSpaces(email);
    }
}
