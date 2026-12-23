package com.agilespace.backend.controller;

import com.agilespace.backend.domain.ActionPlan;
import com.agilespace.backend.domain.ActionPlanTask;
import com.agilespace.backend.security.JwtAuthenticationFilter;
import com.agilespace.backend.service.ActionPlanService;
import jakarta.servlet.http.HttpServletRequest;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.MockitoAnnotations;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.server.ResponseStatusException;

import java.util.Arrays;
import java.util.List;
import java.util.Set;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

public class ActionPlanControllerTest {

    @Mock
    private ActionPlanService service;

    @Mock
    private com.agilespace.backend.service.SquadAccessService squadAccessService;

    @InjectMocks
    private ActionPlanController controller;

    @BeforeEach
    public void setup() {
        MockitoAnnotations.openMocks(this);
    }

    private HttpServletRequest mockRequest(String userId, String role) {
        HttpServletRequest request = mock(HttpServletRequest.class);
        lenient().when(request.getAttribute(JwtAuthenticationFilter.ATTR_USER_ID)).thenReturn(userId);
        lenient().when(request.getAttribute(JwtAuthenticationFilter.ATTR_USER_ROLE)).thenReturn(role);
        return request;
    }

    @Test
    public void testCreateBoard() {
        ActionPlan board = new ActionPlan();
        when(service.createBoard(board)).thenReturn(board);

        ResponseEntity<ActionPlan> response = controller.createBoard(board, mockRequest("u1", "MEMBER"));

        assertEquals(HttpStatus.CREATED, response.getStatusCode());
        assertEquals("u1", board.getCreatorId(), "creatorId deve vir do token, nunca do corpo");
        verify(service, times(1)).createBoard(board);
    }

    @Test
    public void testGetBoardByIdSuccess() {
        UUID id = UUID.randomUUID();
        ActionPlan board = new ActionPlan(); // isPublic=true por padrão
        when(service.getBoardById(id)).thenReturn(board);

        ResponseEntity<ActionPlan> response = controller.getBoardById(id, mockRequest("u1", "MEMBER"));

        assertEquals(HttpStatus.OK, response.getStatusCode());
    }

    @Test
    public void testGetBoardByIdNotFound() {
        UUID id = UUID.randomUUID();
        when(service.getBoardById(id)).thenThrow(new IllegalArgumentException());

        // requireBoardAccess já resolve "board inexistente" como ResponseStatusException(NOT_FOUND)
        // antes mesmo do catch(IllegalArgumentException) do controller ser alcançado — em produção o
        // Spring converte isso pra 404 normalmente, mas nesse teste unitário (sem dispatcher) a
        // exceção se propaga.
        ResponseStatusException ex = assertThrows(ResponseStatusException.class,
                () -> controller.getBoardById(id, mockRequest("u1", "MEMBER")));
        assertEquals(HttpStatus.NOT_FOUND, ex.getStatusCode());
    }

    @Test
    public void testGetPrivateBoardRejectsNonParticipant() {
        UUID id = UUID.randomUUID();
        ActionPlan board = new ActionPlan();
        board.setIsPublic(false);
        board.setCreatorId("dono");
        when(service.getBoardById(id)).thenReturn(board);

        ResponseStatusException ex = assertThrows(ResponseStatusException.class,
                () -> controller.getBoardById(id, mockRequest("intruso", "MEMBER")));
        assertEquals(HttpStatus.FORBIDDEN, ex.getStatusCode());
    }

    @Test
    public void testGetPrivateBoardAllowsParticipant() {
        UUID id = UUID.randomUUID();
        ActionPlan board = new ActionPlan();
        board.setIsPublic(false);
        board.setCreatorId("dono");
        board.setParticipantIds(Set.of("participante"));
        when(service.getBoardById(id)).thenReturn(board);

        ResponseEntity<ActionPlan> response = controller.getBoardById(id, mockRequest("participante", "MEMBER"));

        assertEquals(HttpStatus.OK, response.getStatusCode());
    }

    @Test
    public void testListBoardsBySprintId() {
        ActionPlan board = new ActionPlan();
        when(service.listBoardsBySprintId("SPRINT-1")).thenReturn(Arrays.asList(board));

        ResponseEntity<List<ActionPlan>> response = controller.listBoards("SPRINT-1", null, mockRequest("u1", "MEMBER"));

        assertEquals(HttpStatus.OK, response.getStatusCode());
        assertEquals(1, response.getBody().size());
    }

    @Test
    public void testListBoardsWithoutSprintIdReturnsEmpty() {
        ResponseEntity<List<ActionPlan>> response = controller.listBoards(null, null, mockRequest("u1", "MEMBER"));

        assertEquals(HttpStatus.OK, response.getStatusCode());
        assertEquals(0, response.getBody().size());
        verify(service, never()).listBoardsBySprintId(any());
    }

    @Test
    public void testListTasks() {
        UUID id = UUID.randomUUID();
        ActionPlan board = new ActionPlan();
        when(service.getBoardById(id)).thenReturn(board);
        when(service.listTasks(id)).thenReturn(Arrays.asList(new ActionPlanTask()));

        ResponseEntity<List<ActionPlanTask>> response = controller.listTasks(id, mockRequest("u1", "MEMBER"));

        assertEquals(HttpStatus.OK, response.getStatusCode());
        assertEquals(1, response.getBody().size());
    }

    @Test
    public void testAddParticipantRejectsNonParticipantOnPrivateBoard() {
        UUID id = UUID.randomUUID();
        ActionPlan board = new ActionPlan();
        board.setIsPublic(false);
        board.setCreatorId("dono");
        when(service.getBoardById(id)).thenReturn(board);

        ResponseStatusException ex = assertThrows(ResponseStatusException.class,
                () -> controller.addParticipant(id, "intruso", mockRequest("intruso", "MEMBER")));
        assertEquals(HttpStatus.FORBIDDEN, ex.getStatusCode());
        verify(service, never()).addParticipant(any(), any());
    }

    @Test
    public void testCreateTask_authorComesFromTokenAndBoardFromPath() {
        UUID id = UUID.randomUUID();
        when(service.getBoardById(id)).thenReturn(new ActionPlan());
        ActionPlanTask task = new ActionPlanTask();
        when(service.createTask(id, task, "u1")).thenReturn(task);

        ResponseEntity<ActionPlanTask> response = controller.createTask(id, task, mockRequest("u1", "MEMBER"));

        assertEquals(HttpStatus.CREATED, response.getStatusCode());
        verify(service).createTask(id, task, "u1");
    }

    @Test
    public void testUpdateTask_privateBoardOfTaskRejectsOutsider() {
        UUID taskId = UUID.randomUUID();
        UUID boardId = UUID.randomUUID();
        ActionPlan board = new ActionPlan();
        board.setIsPublic(false);
        board.setCreatorId("dono");
        when(service.getTaskBoardId(taskId)).thenReturn(boardId);
        when(service.getBoardById(boardId)).thenReturn(board);

        ResponseStatusException ex = assertThrows(ResponseStatusException.class,
                () -> controller.updateTask(taskId, new ActionPlanTask(), mockRequest("intruso", "MEMBER")));
        assertEquals(HttpStatus.FORBIDDEN, ex.getStatusCode());
        verify(service, never()).updateTask(any(), any(), any());
    }

    @Test
    public void testUpdateAndDeleteTask_unknownTaskIs404() {
        UUID taskId = UUID.randomUUID();
        when(service.getTaskBoardId(taskId)).thenThrow(new IllegalArgumentException("nope"));

        assertEquals(HttpStatus.NOT_FOUND, assertThrows(ResponseStatusException.class,
                () -> controller.updateTask(taskId, new ActionPlanTask(), mockRequest("u1", "MEMBER"))).getStatusCode());
        assertEquals(HttpStatus.NOT_FOUND, assertThrows(ResponseStatusException.class,
                () -> controller.deleteTask(taskId, mockRequest("u1", "MEMBER"))).getStatusCode());
    }

    @Test
    public void testAddParticipant_onlySelfUnlessCreatorOrAdmin() {
        UUID id = UUID.randomUUID();
        ActionPlan board = new ActionPlan();
        board.setCreatorId("dono");
        when(service.getBoardById(id)).thenReturn(board);
        when(service.addParticipant(any(), any())).thenReturn(board);

        // sem parâmetro: entra quem chama
        controller.addParticipant(id, null, mockRequest("u1", "MEMBER"));
        verify(service).addParticipant(id, "u1");

        // tentar adicionar outra pessoa é proibido
        assertEquals(HttpStatus.FORBIDDEN, assertThrows(ResponseStatusException.class,
                () -> controller.addParticipant(id, "u2", mockRequest("u1", "MEMBER"))).getStatusCode());

        // o criador pode
        controller.addParticipant(id, "u2", mockRequest("dono", "MEMBER"));
        verify(service).addParticipant(id, "u2");
    }

    @Test
    public void testErrorHandler_keepsPortugueseMessage() {
        ResponseEntity<java.util.Map<String, String>> response = controller.handleStatus(
                new ResponseStatusException(HttpStatus.BAD_REQUEST, "O título é obrigatório."));

        assertEquals("O título é obrigatório.", response.getBody().get("message"));
    }

    @Test
    public void testUpdateBoardByCreatorAndAdminButNotOthers() {
        UUID id = UUID.randomUUID();
        ActionPlan board = new ActionPlan();
        board.setCreatorId("u1");
        when(service.getBoardById(id)).thenReturn(board);
        ActionPlan body = new ActionPlan();
        when(service.updateBoard(id, body)).thenReturn(board);

        assertEquals(HttpStatus.OK, controller.updateBoard(id, body, mockRequest("u1", "MEMBER")).getStatusCode());
        assertEquals(HttpStatus.OK, controller.updateBoard(id, body, mockRequest("adm", "ADMIN")).getStatusCode());
        ResponseStatusException ex = assertThrows(ResponseStatusException.class,
                () -> controller.updateBoard(id, body, mockRequest("u2", "MEMBER")));
        assertEquals(HttpStatus.FORBIDDEN, ex.getStatusCode());
    }

    @Test
    public void testDeleteBoardOnlyCreatorOrAdmin() {
        UUID id = UUID.randomUUID();
        ActionPlan board = new ActionPlan();
        board.setCreatorId("u1");
        when(service.getBoardById(id)).thenReturn(board);

        ResponseStatusException ex = assertThrows(ResponseStatusException.class,
                () -> controller.deleteBoard(id, mockRequest("u2", "MEMBER")));
        assertEquals(HttpStatus.FORBIDDEN, ex.getStatusCode());
        verify(service, never()).deleteBoard(id);

        assertEquals(HttpStatus.NO_CONTENT, controller.deleteBoard(id, mockRequest("u1", "MEMBER")).getStatusCode());
        verify(service).deleteBoard(id);
    }

    @Test
    public void listBoardsBySquadChecksAccessAndHidesPrivateOnes() {
        ActionPlan pub = new ActionPlan();
        pub.setIsPublic(true);
        ActionPlan priv = new ActionPlan();
        priv.setIsPublic(false);
        priv.setCreatorId("outro");
        when(service.listBoardsBySquad("SQA")).thenReturn(Arrays.asList(pub, priv));

        ResponseEntity<List<ActionPlan>> response = controller.listBoards(null, "SQA", mockRequest("u1", "MEMBER"));

        assertEquals(List.of(pub), response.getBody());
        verify(squadAccessService).requireSquadReadAccess(eq("SQA"), any());
    }

    @Test
    public void listBoardsBySquadWithoutAccessIs403() {
        doThrow(new ResponseStatusException(HttpStatus.FORBIDDEN)).when(squadAccessService).requireSquadReadAccess(eq("SQX"), any());
        assertThrows(ResponseStatusException.class, () -> controller.listBoards(null, "SQX", mockRequest("u1", "MEMBER")));
        verify(service, never()).listBoardsBySquad(any());
    }

    @Test
    public void testListBoardsBySprintIdHidesPlansFromOtherSquads() {
        ActionPlan alheio = new ActionPlan();
        alheio.setSquadId("OUTRA");
        when(service.listBoardsBySprintId("SPRINT-1")).thenReturn(Arrays.asList(alheio, new ActionPlan()));

        assertEquals(1, controller.listBoards("SPRINT-1", null, mockRequest("u1", "MEMBER")).getBody().size());
    }

    private ActionPlan planoDaSquad(UUID id, boolean publico) {
        ActionPlan b = new ActionPlan();
        b.setCreatorId("dono");
        b.setSquadId("SQ1");
        b.setIsPublic(publico);
        when(service.getBoardById(id)).thenReturn(b);
        return b;
    }

    @Test
    public void planoPublicoDeSquad_quemEDeForaLeMasNaoEdita() {
        UUID id = UUID.randomUUID();
        planoDaSquad(id, true);
        HttpServletRequest fora = mockRequest("visita", "MEMBER");
        assertEquals(HttpStatus.OK, controller.getBoardById(id, fora).getStatusCode());
        var e = assertThrows(org.springframework.web.server.ResponseStatusException.class,
                () -> controller.createTask(id, new com.agilespace.backend.domain.ActionPlanTask(), fora));
        assertEquals(HttpStatus.FORBIDDEN, e.getStatusCode());

        HttpServletRequest daSquad = mockRequest("colega", "MEMBER");
        when(squadAccessService.matchesSquad("SQ1", daSquad)).thenReturn(true);
        assertEquals(HttpStatus.CREATED, controller.createTask(id, new com.agilespace.backend.domain.ActionPlanTask(), daSquad).getStatusCode());
    }

    @Test
    public void lideranca_cuidaDoPlanoPrivadoSoQuandoQuemCriouSaiu() {
        UUID id = UUID.randomUUID();
        planoDaSquad(id, false);
        HttpServletRequest lider = mockRequest("lider", "MEMBER");
        when(squadAccessService.hasLeadershipLink("lider", "SQ1")).thenReturn(true);
        when(squadAccessService.hasMembershipLink("dono", "SQ1")).thenReturn(true);
        assertThrows(org.springframework.web.server.ResponseStatusException.class, () -> controller.deleteBoard(id, lider));

        when(squadAccessService.hasMembershipLink("dono", "SQ1")).thenReturn(false);
        assertEquals(HttpStatus.NO_CONTENT, controller.deleteBoard(id, lider).getStatusCode());
    }
}
