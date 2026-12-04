package com.example.hr_management_backend.features.scribbil.controller;

import com.example.hr_management_backend.features.scribbil.dto.*;
import com.example.hr_management_backend.features.scribbil.service.DrawGuessGameService;
import com.example.hr_management_backend.features.scribbil.service.WordDictionaryService;
import lombok.RequiredArgsConstructor;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.*;

import java.util.List;
import java.util.Map;

@RestController
@RequestMapping("/api/games/draw-and-guess")
@CrossOrigin(origins = "*")
@RequiredArgsConstructor
public class DrawGuessController {

    private final DrawGuessGameService gameService;
    private final WordDictionaryService wordDictionaryService;

    @PostMapping("/rooms")
    public ResponseEntity<DrawGuessRoomResponse> createRoom(
            @jakarta.validation.Valid @RequestBody CreateDrawGuessRoomRequest request,
            Authentication authentication) {
        DrawGuessRoomResponse response = gameService.createRoom(request, authentication.getName());
        return ResponseEntity.ok(response);
    }

    @PostMapping("/rooms/join")
    public ResponseEntity<DrawGuessRoomResponse> joinRoom(
            @jakarta.validation.Valid @RequestBody JoinDrawGuessRoomRequest request,
            Authentication authentication) {
        DrawGuessRoomResponse response = gameService.joinRoom(request, authentication.getName());
        return ResponseEntity.ok(response);
    }

    @GetMapping("/rooms/{roomCode}")
    public ResponseEntity<DrawGuessRoomResponse> getRoomDetails(
            @PathVariable String roomCode,
            Authentication authentication) {
        DrawGuessRoomResponse response = gameService.getRoomDetails(roomCode, authentication.getName());
        return ResponseEntity.ok(response);
    }

    @GetMapping("/rooms/{roomCode}/state")
    public ResponseEntity<DrawGuessGameStateDto> getGameState(
            @PathVariable String roomCode,
            Authentication authentication) {
        DrawGuessGameStateDto response = gameService.getGameState(roomCode, authentication.getName());
        return ResponseEntity.ok(response);
    }

    @PostMapping("/rooms/{roomCode}/start")
    public ResponseEntity<Map<String, String>> startGame(
            @PathVariable String roomCode,
            Authentication authentication) {
        gameService.startGame(roomCode, authentication.getName());
        return ResponseEntity.ok(Map.of("message", "Game starting"));
    }

    @PostMapping("/rooms/{roomCode}/restart")
    public ResponseEntity<Map<String, String>> restartGame(
            @PathVariable String roomCode,
            @jakarta.validation.Valid @RequestBody(required = false) RestartDrawGuessRoomRequest request,
            Authentication authentication) {
        gameService.restartGame(roomCode, request, authentication.getName());
        return ResponseEntity.ok(Map.of("message", "Game restarting"));
    }

    @PostMapping("/rooms/{roomCode}/select-word")
    public ResponseEntity<Map<String, String>> selectWord(
            @PathVariable String roomCode,
            @jakarta.validation.Valid @RequestBody WordSelectionRequest body,
            Authentication authentication) {
        gameService.selectWord(roomCode, body.getWord(), authentication.getName());
        return ResponseEntity.ok(Map.of("message", "Word selected"));
    }

    @PostMapping("/rooms/{roomCode}/guess")
    public ResponseEntity<GuessResultDto> submitGuess(
            @PathVariable String roomCode,
            @jakarta.validation.Valid @RequestBody GuessSubmissionDto body,
            Authentication authentication) {
        GuessResultDto result = gameService.submitGuess(roomCode, body.getGuess(), authentication.getName());
        return ResponseEntity.ok(result);
    }

    @lombok.Data
    public static class WordSelectionRequest {
        @jakarta.validation.constraints.NotBlank(message = "Word cannot be blank")
        @jakarta.validation.constraints.Size(max = 100, message = "Word must not exceed 100 characters")
        private String word;
    }

    @GetMapping("/categories")
    public ResponseEntity<List<String>> getCategories() {
        return ResponseEntity.ok(wordDictionaryService.getAvailableCategories());
    }
}
