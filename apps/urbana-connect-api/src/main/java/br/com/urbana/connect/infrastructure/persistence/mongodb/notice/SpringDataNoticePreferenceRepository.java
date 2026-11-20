package br.com.urbana.connect.infrastructure.persistence.mongodb.notice;

import org.springframework.data.mongodb.repository.MongoRepository;

public interface SpringDataNoticePreferenceRepository
        extends MongoRepository<NoticePreferenceDocument, String> {
}
