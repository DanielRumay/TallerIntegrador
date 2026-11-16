package com.example.tallerintegrador.service.academico;

import com.example.tallerintegrador.DTO.LoginRequest;
import com.example.tallerintegrador.DTO.UserDto;
import com.example.tallerintegrador.repository.UserRepository;
import com.example.tallerintegrador.service.util.JwtService;
import lombok.RequiredArgsConstructor;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.security.crypto.password.PasswordEncoder; // <-- NUEVO IMPORT
import org.springframework.stereotype.Service;

import java.util.Optional;

@Service
@RequiredArgsConstructor
public class AuthService {

    private final UserRepository usuarioRepository;
    private final JwtService jwtService;
    private final PasswordEncoder passwordEncoder;
    private final com.example.tallerintegrador.repository.RegistroAccesoRepository registroAccesoRepository;

    /** Transaccional: lee el colegio del usuario, una relación perezosa (open-in-view está apagado). */
    @org.springframework.transaction.annotation.Transactional
    public Optional<UserDto> autenticar(LoginRequest request) {
        // Correo o usuario; un espacio al copiar y pegar no debe impedir entrar.
        String identificador = request.getEmail() == null ? "" : request.getEmail().trim();
        var usuarioOpt = usuarioRepository.findByCorreo(identificador);

        if (usuarioOpt.isEmpty()) {
            System.out.println("Falla: El correo o usuario no existe en la BD.");
            return Optional.empty();
        }

        var usuario = usuarioOpt.get();

        // Un colegio desactivado no admite inicios de sesión de sus usuarios.
        if (usuario.getRol() != com.example.tallerintegrador.entidades.postgres.Rol.SUPERADMIN
                && (usuario.getColegio() == null || !usuario.getColegio().isActivo())) {
            throw new IllegalStateException("El acceso de tu institución está desactivado. Comunícate con el administrador.");
        }

        if (usuario.isCuentaBloqueada()) {
            throw new IllegalStateException("La cuenta está bloqueada temporalmente debido a múltiples intentos fallidos de inicio de sesión. Por favor, contacte al administrador.");
        }

        boolean passwordCoincide = passwordEncoder.matches(request.getPassword(), usuario.getPassword());

        if (passwordCoincide) {
            System.out.println("🎉 Login exitoso para: " + usuario.getCorreo());

            if (usuario.getIntentosFallidos() > 0) {
                usuario.setIntentosFallidos(0);
                usuarioRepository.save(usuario);
            }

            // Constancia del acceso (ver RegistroAcceso). Si falla, se registra en el log y el
            // alumno entra igual: no poder medir una visita no justifica dejarlo fuera.
            try {
                registroAccesoRepository.save(
                        new com.example.tallerintegrador.entidades.postgres.RegistroAcceso(usuario, usuario.getRol().name()));
            } catch (Exception e) {
                System.out.println("No se pudo registrar el acceso de " + usuario.getCorreo() + ": " + e.getMessage());
            }

            String tokenGenerado = jwtService.generarToken(
                    String.valueOf(usuario.getId()),
                    usuario.getCorreo(),
                    usuario.getRol().name()
            );

            return Optional.of(UserDto.builder()
                    .id(String.valueOf(usuario.getId()))
                    .email(usuario.getCorreo())
                    .role(usuario.getRol().name())
                    .name(usuario.getNombre())
                    .token(tokenGenerado)
                    .consentimientoAceptado(usuario.isConsentimientoAceptado())
                    .requiresPasswordSetup(usuario.isRequiresPasswordSetup())
                    .colegio(usuario.getColegio() == null ? null : usuario.getColegio().getNombre())
                    .permisos(usuario.getPermisos().stream().map(Enum::name).sorted().toList())
                    .adminPrincipal(usuario.isAdminPrincipal())
                    .build());
        }
        
        int nuevosIntentos = usuario.getIntentosFallidos() + 1;
        usuario.setIntentosFallidos(nuevosIntentos);
        if (nuevosIntentos >= 5) {
            usuario.setCuentaBloqueada(true);
            usuarioRepository.save(usuario);
            throw new IllegalStateException("La cuenta ha sido bloqueada tras 5 intentos fallidos de inicio de sesión. Por favor, contacte al administrador.");
        }
        usuarioRepository.save(usuario);
        System.out.println("Falla: Contraseña incorrecta. Intentos fallidos: " + nuevosIntentos);
        throw new IllegalArgumentException("Credenciales incorrectas. Intentos fallidos: " + nuevosIntentos + "/5");
    }

    public boolean registrarConsentimiento(String correo, String version) {
        var usuarioOpt = usuarioRepository.findByCorreo(correo);
        if (usuarioOpt.isPresent()) {
            var usuario = usuarioOpt.get();
            usuario.setConsentimientoAceptado(true);
            usuario.setFechaAceptacionConsentimiento(java.time.LocalDateTime.now());
            usuario.setVersionPoliticaAceptada(version);
            usuarioRepository.save(usuario);
            return true;
        }
        return false;
    }

    /**
     * Primer cambio de contraseña. El endpoint es público (aún no hay sesión), así que exige la
     * contraseña temporal: sin ella, cualquiera que conociera el correo de una cuenta nueva
     * (incluido el superadmin) podía fijarle la contraseña y quedarse con ella. Los intentos
     * fallidos cuentan para el mismo bloqueo que el login.
     */
    public boolean setupPassword(String correo, String contrasenaActual, String nuevaContrasena) {
        if (nuevaContrasena == null || nuevaContrasena.trim().length() < 6) {
            throw new IllegalArgumentException("La contraseña debe tener al menos 6 caracteres.");
        }
        var usuarioOpt = usuarioRepository.findByCorreo(correo == null ? "" : correo.trim());
        if (usuarioOpt.isPresent()) {
            var usuario = usuarioOpt.get();
            if (usuario.isRequiresPasswordSetup()) {
                if (usuario.isCuentaBloqueada()) {
                    throw new IllegalStateException("La cuenta está bloqueada. Por favor, contacte al administrador.");
                }
                if (contrasenaActual == null || !passwordEncoder.matches(contrasenaActual, usuario.getPassword())) {
                    int intentos = usuario.getIntentosFallidos() + 1;
                    usuario.setIntentosFallidos(intentos);
                    if (intentos >= 5) usuario.setCuentaBloqueada(true);
                    usuarioRepository.save(usuario);
                    throw new IllegalArgumentException("La contraseña temporal no es correcta.");
                }
                if (passwordEncoder.matches(nuevaContrasena, usuario.getPassword())) {
                    throw new IllegalArgumentException("La nueva contraseña debe ser distinta de la temporal.");
                }
                usuario.setIntentosFallidos(0);
                usuario.setPassword(passwordEncoder.encode(nuevaContrasena));
                usuario.setRequiresPasswordSetup(false);
                usuario.setConsentimientoAceptado(true);
                usuario.setFechaAceptacionConsentimiento(java.time.LocalDateTime.now());
                usuario.setVersionPoliticaAceptada("v2.0 (Setup)");
                usuarioRepository.save(usuario);
                return true;
            }
        }
        return false;
    }
}