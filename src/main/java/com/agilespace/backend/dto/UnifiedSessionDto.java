package com.agilespace.backend.dto;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

@Data
@NoArgsConstructor
@AllArgsConstructor
@Builder
public class UnifiedSessionDto {
    private String id;
    private String type;
    private String title;
    private String creatorId;
    /** Nome de quem criou (a coluna de autor guarda o id da conta ou o e-mail); null quando não dá para resolver. */
    private String creatorName;
    private String createdAt;
    private Integer participantCount;
}
