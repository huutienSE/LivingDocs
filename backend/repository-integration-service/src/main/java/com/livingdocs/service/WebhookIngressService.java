package com.livingdocs.service;

import com.livingdocs.webhook.PreparedWebhook;
import java.io.InputStream;
import java.util.List;
import java.util.Map;

/** Internal transport seam. Transfers ownership of the input stream; never sends an HTTP success ACK. */
public interface WebhookIngressService {
    PreparedWebhook prepare(InputStream input,Map<String,List<String>> headers,byte[] secret);
}
