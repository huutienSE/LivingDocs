package com.livingdocs.identity.service;

import com.livingdocs.identity.model.AuthorityCommands.CreateTenantWithInitialOwner;
import java.util.UUID;

public interface TenantProvisioningOperations {
    UUID create(CreateTenantWithInitialOwner command);
}
