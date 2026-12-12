package com.livingdocs.analysis.service;

import com.livingdocs.analysis.kafka.DocumentPublishedEventDecoder.Event;

public interface DocumentPublishedReconcilerService {
	String reconcile(Event event, String hash);

	void quarantine(String topic, int partition, long offset, String hash, String code);
}
