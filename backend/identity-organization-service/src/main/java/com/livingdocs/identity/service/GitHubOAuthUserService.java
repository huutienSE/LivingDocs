package com.livingdocs.identity.service;

import org.springframework.security.oauth2.client.userinfo.OAuth2UserRequest;
import org.springframework.security.oauth2.client.userinfo.OAuth2UserService;
import org.springframework.security.oauth2.core.user.OAuth2User;

/** Maps GitHub login identity; repository installation credentials belong to S02. */
public interface GitHubOAuthUserService extends OAuth2UserService<OAuth2UserRequest, OAuth2User> {}
