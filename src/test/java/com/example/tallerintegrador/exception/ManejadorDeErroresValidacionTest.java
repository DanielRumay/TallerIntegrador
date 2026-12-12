package com.example.tallerintegrador.exception;

import com.example.tallerintegrador.DTO.CreateUserRequest;
import jakarta.validation.Valid;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

class ManejadorDeErroresValidacionTest {

    @RestController
    static class Formulario {
        @PostMapping("/crear")
        ResponseEntity<?> crear(@Valid @RequestBody CreateUserRequest r) {
            return ResponseEntity.ok().build();
        }
    }

    private MockMvc mvc;

    @BeforeEach
    void preparar() {
        mvc = MockMvcBuilders.standaloneSetup(new Formulario()).setControllerAdvice(new ManejadorDeErrores()).build();
    }

    @Test
    @DisplayName("Una contraseña corta devuelve 400 con el mensaje que muestra el formulario")
    void contrasenaCorta() throws Exception {
        mvc.perform(post("/crear").contentType(MediaType.APPLICATION_JSON)
                        .content("{\"name\":\"Ana\",\"email\":\"ana.perez\",\"role\":\"ALUMNO\",\"password\":\"123\"}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.message").value("La contraseña debe tener al menos 6 caracteres"))
                .andExpect(jsonPath("$.codigo").value("DATOS_INVALIDOS"))
                .andExpect(jsonPath("$.errores.password").value("La contraseña debe tener al menos 6 caracteres"));
    }

    @Test
    @DisplayName("Datos válidos pasan sin tocar el manejador")
    void datosValidos() throws Exception {
        mvc.perform(post("/crear").contentType(MediaType.APPLICATION_JSON)
                        .content("{\"name\":\"Ana\",\"email\":\"ana.perez\",\"role\":\"ALUMNO\",\"password\":\"123456\"}"))
                .andExpect(status().isOk());
    }
}
