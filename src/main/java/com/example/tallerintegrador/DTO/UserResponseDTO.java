package com.example.tallerintegrador.DTO;

public record UserResponseDTO(
        Long id,
        String nombre,
        String correo,
        String rol,
        boolean cuentaBloqueada,
        Long gradoId,
        String grado,
        Long seccionId,
        String seccion
) {}