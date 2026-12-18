package io.carabo.app.service;

import io.quarkus.scheduler.Scheduled;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;
import org.jboss.logging.Logger;

@ApplicationScoped
public class DocumentBatchProcessor {
    private static final Logger LOG = Logger.getLogger(DocumentBatchProcessor.class);
    @Inject DocumentService documents;

    @Scheduled(every = "15s", identity = "document-ingestion-submit", concurrentExecution = Scheduled.ConcurrentExecution.SKIP)
    void submitPending() {
        for (var id : documents.findUnsubmittedBatchDocuments()) {
            try {
                var claim = documents.claimBatchDocument(id);
                if (claim == null) continue;
                DocumentService.SendResult result = null;
                try {
                    result = documents.transmitBatchDocument(claim);
                } catch (RuntimeException error) {
                    LOG.warnf("Resultado de envío incierto para %s: %s", id, error.getClass().getSimpleName());
                }
                documents.recordBatchSubmission(claim, result);
            } catch (RuntimeException error) {
                LOG.errorf("El proceso del lote se interrumpió para %s: %s", id, error.getClass().getSimpleName());
            }
        }
    }
}
