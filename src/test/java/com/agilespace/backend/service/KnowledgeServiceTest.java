package com.agilespace.backend.service;

import com.agilespace.backend.domain.KnowledgeDocument;
import com.agilespace.backend.repository.KnowledgeRepository;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageImpl;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Pageable;
import org.springframework.web.server.ResponseStatusException;

import java.util.Arrays;
import java.util.Collections;
import java.util.HashSet;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.*;

@ExtendWith(MockitoExtension.class)
@DisplayName("KnowledgeService - Base de Conhecimento e Integração com TDN")
class KnowledgeServiceTest {

    @Mock
    private KnowledgeRepository repository;

    @Mock
    private com.agilespace.backend.repository.KnowledgeDocumentVersionRepository versionRepository;

    @Mock
    private com.agilespace.backend.repository.UserRepository userRepository;

    @Mock
    private SquadAccessService squadAccessService;

    @org.mockito.Spy
    private com.fasterxml.jackson.databind.ObjectMapper objectMapper = new com.fasterxml.jackson.databind.ObjectMapper();

    @InjectMocks
    private KnowledgeService service;

    @Nested
    @DisplayName("Consulta e Listagem de Artigos")
    class SearchAndListTests {

        @Test
        @DisplayName("Deve listar só publicados e indexados quando sem filtros")
        void shouldListActiveDocumentsWithoutFilter() {
            Page<KnowledgeDocument> page = new PageImpl<>(Collections.singletonList(new KnowledgeDocument()));
            when(repository.findByStatusIn(eq(KnowledgeService.LISTED_STATUSES), any(Pageable.class))).thenReturn(page);

            Page<KnowledgeDocument> result = service.listDocuments(null, null, PageRequest.of(0, 10));

            assertEquals(1, result.getTotalElements());
            verify(repository).findByStatusIn(eq(KnowledgeService.LISTED_STATUSES), any(Pageable.class));
        }

        @Test
        @DisplayName("Deve buscar e filtrar por termos e tags")
        void shouldFilterByQueryAndTags() {
            KnowledgeDocument doc = KnowledgeDocument.builder()
                    .tags(new HashSet<>(Arrays.asList("react", "architecture")))
                    .build();
            Page<KnowledgeDocument> page = new PageImpl<>(Collections.singletonList(doc));
            when(repository.searchByStatuses(eq("arquitetura"), eq(KnowledgeService.LISTED_STATUSES), any(Pageable.class))).thenReturn(page);

            Set<String> tags = Collections.singleton("react");
            Page<KnowledgeDocument> result = service.listDocuments("arquitetura", tags, PageRequest.of(0, 10));

            assertEquals(1, result.getTotalElements());
        }

        @Test
        @DisplayName("Deve buscar documento por ID")
        void shouldGetDocumentById() {
            UUID docId = UUID.randomUUID();
            KnowledgeDocument doc = KnowledgeDocument.builder().id(docId).title("Guia de Boas Práticas").build();
            when(repository.findById(docId)).thenReturn(Optional.of(doc));

            KnowledgeDocument result = service.getDocumentById(docId);

            assertNotNull(result);
            assertEquals("Guia de Boas Práticas", result.getTitle());
        }
    }

    @Nested
    @DisplayName("Criação, Atualização e Soft Delete")
    class MutationTests {

        @Test
        @DisplayName("Deve publicar novo documento com status padrão 'published'")
        void shouldSaveNewDocumentAsPublished() {
            KnowledgeDocument doc = KnowledgeDocument.builder().title("Manual Portal Tech V&D").build();
            when(repository.save(any(KnowledgeDocument.class))).thenAnswer(i -> i.getArgument(0));

            KnowledgeDocument saved = service.saveOrUpdateDocument(doc);

            assertEquals("published", saved.getStatus());
            verify(repository).save(doc);
        }

        @Test
        @DisplayName("Deve realizar soft-delete quando o próprio autor apaga")
        void shouldSoftDeleteDocumentWhenCallerIsAuthor() {
            UUID docId = UUID.randomUUID();
            KnowledgeDocument existing = KnowledgeDocument.builder().id(docId).status("published").authorId("autor-original").build();

            when(repository.findById(docId)).thenReturn(Optional.of(existing));
            when(repository.save(any(KnowledgeDocument.class))).thenAnswer(i -> i.getArgument(0));

            KnowledgeDocument deleted = service.deleteDocument(docId, "autor-original", false);

            assertEquals("deleted", deleted.getStatus());
            assertEquals("autor-original", deleted.getDeletedBy());
            assertNotNull(deleted.getDeletedAt());
        }

        @Test
        @DisplayName("ADMIN pode apagar documento de outro autor")
        void shouldAllowAdminToDeleteAnyDocument() {
            UUID docId = UUID.randomUUID();
            KnowledgeDocument existing = KnowledgeDocument.builder().id(docId).status("published").authorId("autor-original").build();

            when(repository.findById(docId)).thenReturn(Optional.of(existing));
            when(repository.save(any(KnowledgeDocument.class))).thenAnswer(i -> i.getArgument(0));

            KnowledgeDocument deleted = service.deleteDocument(docId, "admin-boss", true);

            assertEquals("deleted", deleted.getStatus());
            assertEquals("admin-boss", deleted.getDeletedBy());
        }

        @Test
        @DisplayName("Deve rejeitar exclusão por quem não é autor nem ADMIN")
        void shouldRejectDeleteByNonAuthorNonAdmin() {
            UUID docId = UUID.randomUUID();
            KnowledgeDocument existing = KnowledgeDocument.builder().id(docId).status("published").authorId("autor-original").build();

            when(repository.findById(docId)).thenReturn(Optional.of(existing));

            assertThrows(ResponseStatusException.class, () -> service.deleteDocument(docId, "intruso", false));
            verify(repository, never()).save(any());
        }

        @Test
        @DisplayName("Deve incrementar contador de visualizações do documento")
        void shouldIncrementViews() {
            UUID docId = UUID.randomUUID();
            KnowledgeDocument existing = KnowledgeDocument.builder().id(docId).views(10).build();

            when(repository.findById(docId)).thenReturn(Optional.of(existing));

            KnowledgeDocument result = service.incrementViews(docId);

            assertEquals(11, result.getViews());
            // Só o contador: gravar o documento mudaria o "atualizado em" a cada leitura.
            verify(repository).incrementViews(docId);
            verify(repository, never()).save(any());
        }
    }

    @Test
    public void salvarPorCimaDeVersaoMaisNovaERecusado() {
        var gravado = java.time.LocalDateTime.of(2026, 12, 23, 12, 0);
        KnowledgeDocument atual = new KnowledgeDocument();
        atual.setUpdatedAt(gravado);
        var e = assertThrows(org.springframework.web.server.ResponseStatusException.class,
                () -> org.springframework.test.util.ReflectionTestUtils.invokeMethod(service, "requireNotStale", atual, gravado.minusMinutes(1)));
        assertEquals(409, e.getStatusCode().value());
        assertDoesNotThrow(() -> { org.springframework.test.util.ReflectionTestUtils.invokeMethod(service, "requireNotStale", atual, gravado); });
    }
}
