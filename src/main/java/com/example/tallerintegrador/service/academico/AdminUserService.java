package com.example.tallerintegrador.service.academico;

import com.example.tallerintegrador.DTO.CreateUserRequest;
import com.example.tallerintegrador.DTO.UserResponseDTO;
import com.example.tallerintegrador.entidades.postgres.RegistroAuditoria.Accion;
import com.example.tallerintegrador.entidades.postgres.Rol;
import com.example.tallerintegrador.entidades.postgres.Usuario;
import com.example.tallerintegrador.exception.RecursoNoEncontradoException;
import com.example.tallerintegrador.repository.UserRepository;
import com.example.tallerintegrador.seguridad.ColegioGuard;
import com.example.tallerintegrador.entidades.mongodb.BackupBD;
import com.example.tallerintegrador.repository.mongo.BackupBDRepository;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.io.File;
import java.time.LocalDateTime;
import java.util.List;

@Slf4j
@Service
@RequiredArgsConstructor
public class AdminUserService {

    private final UserRepository userRepository;
    private final PasswordEncoder passwordEncoder;
    private final BackupBDRepository backupBDRepository;
    private final AuditoriaService auditoriaService;
    private final com.example.tallerintegrador.repository.ColegioRepository colegioRepository;
    private final com.example.tallerintegrador.seguridad.ContextoUsuarioService contextoUsuarioService;
    private final CatalogoAcademicoService catalogo;

    /** Si es false, las cuentas nuevas se crean ya verificadas y no se exige cambiar la contraseña. */
    @Value("${app.cuentas.exigir-cambio-contrasena:false}")
    private boolean exigirCambioContrasena;

    static final int MAX_ALUMNOS_POR_ASIGNACION = 500;

    @Value("${spring.datasource.url}")
    private String dbUrl;

    @Value("${spring.datasource.username}")
    private String dbUsername;

    @Value("${spring.datasource.password}")
    private String dbPassword;

    /**
     * Docentes y estudiantes del colegio del administrador. Los administradores no aparecen
     * aquí: se gestionan en AdministradoresService, con sus propias reglas contra la escalada.
     */
    @Transactional(readOnly = true)
    public List<UserResponseDTO> obtenerTodosLosUsuarios() {
        Long colegioId = ColegioGuard.colegioObligatorio();
        return userRepository.findByColegioId(colegioId).stream()
                .filter(u -> u.getRol() == Rol.TEACHER || u.getRol() == Rol.STUDENT)
                .map(this::aDto)
                .toList();
    }

    private UserResponseDTO aDto(Usuario u) {
        return new UserResponseDTO(u.getId(), u.getNombre(), u.getCorreo(), u.getRol().name(), u.isCuentaBloqueada(),
                u.getGrado() == null ? null : u.getGrado().getId(),
                u.getGrado() == null ? null : CatalogoAcademicoService.etiqueta(u.getGrado().getNombre()),
                u.getSeccion() == null ? null : u.getSeccion().getId(),
                u.getSeccion() == null ? null : u.getSeccion().getNombre());
    }

    /** Un docente no tiene grado propio; un alumno nuevo no puede quedarse sin él. */
    private void asignarGradoSiEsAlumno(Usuario nuevo, CreateUserRequest req) {
        if (nuevo.getRol() != Rol.STUDENT) return;
        if (req.gradoId() == null) throw new IllegalArgumentException("Elige el grado del alumno " + req.name() + ".");
        nuevo.setGrado(catalogo.grado(req.gradoId()));
        nuevo.setSeccion(catalogo.seccion(req.seccionId()));
    }

    public Object catalogoAcademico() {
        return catalogo.listar();
    }

    /** Asigna grado y sección a varios alumnos de una vez; todos deben ser del colegio del administrador. */
    @Transactional
    public int asignarGradoSeccion(List<Long> ids, Long gradoId, Long seccionId) {
        if (ids == null || ids.isEmpty()) throw new IllegalArgumentException("Selecciona al menos un alumno.");
        if (ids.size() > MAX_ALUMNOS_POR_ASIGNACION) throw new IllegalArgumentException("Asigna como máximo " + MAX_ALUMNOS_POR_ASIGNACION + " alumnos a la vez.");
        var grado = catalogo.grado(gradoId);
        var seccion = catalogo.seccion(seccionId);
        for (Long id : ids) {
            Usuario alumno = cuentaGestionable(id);
            if (alumno.getRol() != Rol.STUDENT) throw new IllegalArgumentException("Solo los alumnos tienen grado y sección.");
            alumno.setGrado(grado);
            alumno.setSeccion(seccion);
            userRepository.save(alumno);
            auditar(Accion.USUARIO_GRADO_ASIGNADO, alumno, "Grado " + CatalogoAcademicoService.etiqueta(grado.getNombre())
                    + (seccion == null ? " sin sección" : ", sección " + seccion.getNombre()));
        }
        return ids.size();
    }

    /**
     * Docente o estudiante del colegio del administrador. Un id de otro colegio responde como
     * inexistente, y una cuenta de administrador no se toca desde aquí.
     */
    private Usuario cuentaGestionable(Long id) {
        Usuario usuario = userRepository.findById(id)
                .orElseThrow(() -> new RecursoNoEncontradoException("Usuario no encontrado"));
        ColegioGuard.exigir(usuario);
        if (usuario.getRol() != Rol.TEACHER && usuario.getRol() != Rol.STUDENT) {
            throw new IllegalArgumentException("Las cuentas de administrador se gestionan en la sección Administradores.");
        }
        return usuario;
    }

    /** La cuenta nueva pertenece al colegio de quien la crea; nunca se acepta un colegio del cuerpo. */
    private void asignarColegioDelCreador(Usuario nuevo) {
        com.example.tallerintegrador.seguridad.ContextoUsuario ctx = com.example.tallerintegrador.seguridad.ContextoUsuario.actual();
        nuevo.setColegio(colegioRepository.getReferenceById(ColegioGuard.colegioObligatorio()));
        nuevo.setCreadoPorId(ctx == null ? null : ctx.id());
    }

    /**
     * La cuenta se identifica con un correo O con un nombre de usuario, y se guarda tal cual.
     *
     * Antes, si no había arroba, se le pegaba un dominio (@gmail.com o el de DOMINIO_EMAIL):
     * "ana.perez" pasaba a ser "ana.perez@gmail.com", un correo que no existe y que el alumno
     * tenía que recordar para entrar. Ya no se inventa nada.
     */
    private String procesarCorreoInstitucional(String emailInput) {
        return emailInput == null ? null : emailInput.trim();
    }

    @Transactional
    public UserResponseDTO registrarUsuario(CreateUserRequest req) {
        String emailFinal = procesarCorreoInstitucional(req.email());
        if (userRepository.existeCorreo(emailFinal)) {
            throw new RuntimeException("El correo o usuario ya está registrado en el sistema: " + emailFinal);
        }

        if (req.password() == null || req.password().trim().isEmpty()) {
            throw new RuntimeException("La contraseña no puede estar vacía.");
        }

        Usuario nuevoUsuario = new Usuario();
        nuevoUsuario.setNombre(req.name());
        nuevoUsuario.setCorreo(emailFinal);
        nuevoUsuario.setRol(req.role().equalsIgnoreCase("teacher") ? Rol.TEACHER : Rol.STUDENT);

        nuevoUsuario.setPassword(passwordEncoder.encode(req.password()));
        nuevoUsuario.setRequiresPasswordSetup(exigirCambioContrasena);
        asignarColegioDelCreador(nuevoUsuario);
        asignarGradoSiEsAlumno(nuevoUsuario, req);

        Usuario guardado = userRepository.save(nuevoUsuario);
        auditar(Accion.USUARIO_CREADO, guardado, "Cuenta " + guardado.getRol().name() + " creada");

        return aDto(guardado);
    }

    @Transactional
    public void eliminarUsuario(Long id) {
        Usuario usuario = cuentaGestionable(id);
        // flush: si tiene notas, accesos o matrículas, la base lo impide aquí mismo y no se audita un borrado que no ocurrió.
        userRepository.deleteById(id);
        userRepository.flush();
        auditar(Accion.USUARIO_ELIMINADO, usuario, "Cuenta " + usuario.getRol().name() + " eliminada");
        contextoUsuarioService.invalidar(usuario.getCorreo());
    }

    @Transactional
    public List<UserResponseDTO> registrarUsuariosMasivo(List<CreateUserRequest> requests) {
        return requests.stream().map(req -> {
            String emailFinal = procesarCorreoInstitucional(req.email());
            if (userRepository.existeCorreo(emailFinal)) {
                throw new RuntimeException("El correo o usuario ya está registrado en el sistema: " + emailFinal);
            }
            Usuario nuevoUsuario = new Usuario();
            nuevoUsuario.setNombre(req.name());
            nuevoUsuario.setCorreo(emailFinal);
            nuevoUsuario.setRol(req.role().equalsIgnoreCase("teacher") ? Rol.TEACHER : Rol.STUDENT);
            
            // Password genérico temporal y requiere setup
            nuevoUsuario.setPassword(passwordEncoder.encode(req.password() != null && !req.password().trim().isEmpty() ? req.password() : "123456"));
            nuevoUsuario.setRequiresPasswordSetup(exigirCambioContrasena);
            asignarColegioDelCreador(nuevoUsuario);
            asignarGradoSiEsAlumno(nuevoUsuario, req);

            Usuario guardado = userRepository.save(nuevoUsuario);
            auditar(Accion.USUARIO_CREADO, guardado, "Cuenta " + guardado.getRol().name() + " creada (carga masiva)");
            return aDto(guardado);
        }).toList();
    }

    @Transactional
    public void desbloquearUsuario(Long id) {
        Usuario usuario = cuentaGestionable(id);
        usuario.setIntentosFallidos(0);
        usuario.setCuentaBloqueada(false);
        userRepository.save(usuario);
        auditar(Accion.USUARIO_DESBLOQUEADO, usuario, "Cuenta desbloqueada");
        contextoUsuarioService.invalidar(usuario.getCorreo());
    }

    public Object obtenerMetricasAdmin() {
        Long colegioId = ColegioGuard.colegioObligatorio();
        List<Usuario> delColegio = userRepository.findByColegioId(colegioId);
        long totalEstudiantes = delColegio.stream().filter(u -> u.getRol() == Rol.STUDENT).count();
        long totalDocentes = delColegio.stream().filter(u -> u.getRol() == Rol.TEACHER).count();
        long usuariosActivos = delColegio.stream().filter(u -> !u.isCuentaBloqueada()).count();
        
        return java.util.Map.of(
            "totalEstudiantes", totalEstudiantes,
            "totalDocentes", totalDocentes,
            "usuariosActivos", usuariosActivos
        );
    }

    @Transactional
    public boolean toggleBlockUsuario(Long id) {
        Usuario usuario = cuentaGestionable(id);
        usuario.setCuentaBloqueada(!usuario.isCuentaBloqueada());
        // Si lo estamos desbloqueando, reseteamos los intentos
        if (!usuario.isCuentaBloqueada()) {
            usuario.setIntentosFallidos(0);
        }
        userRepository.save(usuario);
        auditar(usuario.isCuentaBloqueada() ? Accion.USUARIO_BLOQUEADO : Accion.USUARIO_DESBLOQUEADO,
                usuario, usuario.isCuentaBloqueada() ? "Cuenta bloqueada" : "Cuenta desbloqueada");
        contextoUsuarioService.invalidar(usuario.getCorreo()); // el bloqueo corta la sesión abierta
        return usuario.isCuentaBloqueada();
    }

    @Transactional
    public void cambiarPasswordUsuario(Long id, String nuevaPassword) {
        if (nuevaPassword == null || nuevaPassword.trim().isEmpty()) {
            throw new RuntimeException("La contraseña no puede estar vacía.");
        }
        Usuario usuario = cuentaGestionable(id);
        usuario.setPassword(passwordEncoder.encode(nuevaPassword));
        userRepository.save(usuario);
        // Nunca se registra la contraseña, solo el hecho.
        auditar(Accion.CONTRASENA_RESTABLECIDA, usuario, "Contraseña restablecida por el administrador");
    }

    private void auditar(Accion accion, Usuario usuario, String detalle) {
        auditoriaService.registrar(accion, "usuario", usuario.getId(), detalle + ": " + usuario.getCorreo());
    }

    @Transactional
    public byte[] generarYGuardarBackup() {
        String pgDumpPath = findPgDumpPath();
        
        String host = "localhost";
        String port = "5432";
        String dbName = "colegio_db";
        
        try {
            if (dbUrl != null && dbUrl.startsWith("jdbc:postgresql://")) {
                String cleanUrl = dbUrl.substring("jdbc:postgresql://".length());
                if (cleanUrl.contains("?")) {
                    cleanUrl = cleanUrl.substring(0, cleanUrl.indexOf("?"));
                }
                String[] parts = cleanUrl.split("/");
                if (parts.length > 0) {
                    String hostPort = parts[0];
                    if (parts.length > 1) {
                        dbName = parts[1];
                    }
                    if (hostPort.contains(":")) {
                        String[] hp = hostPort.split(":");
                        host = hp[0];
                        port = hp[1];
                    } else {
                        host = hostPort;
                    }
                }
            }
        } catch (Exception e) {
            // Ignorar y usar fallbacks por defecto
        }

        try {
            ProcessBuilder pb = new ProcessBuilder(
                pgDumpPath,
                "-h", host,
                "-p", port,
                "-U", dbUsername,
                "-F", "p",
                dbName
            );
            pb.environment().put("PGPASSWORD", dbPassword);
            
            Process process = pb.start();
            
            java.io.InputStream is = process.getInputStream();
            java.io.ByteArrayOutputStream bos = new java.io.ByteArrayOutputStream();
            byte[] buffer = new byte[4096];
            int bytesRead;
            while ((bytesRead = is.read(buffer)) != -1) {
                bos.write(buffer, 0, bytesRead);
            }
            
            java.io.InputStream es = process.getErrorStream();
            java.io.ByteArrayOutputStream errorBos = new java.io.ByteArrayOutputStream();
            while ((bytesRead = es.read(buffer)) != -1) {
                errorBos.write(buffer, 0, bytesRead);
            }
            
            int exitCode = process.waitFor();
            if (exitCode != 0) {
                String errorMsg = errorBos.toString("UTF-8");
                throw new RuntimeException("pg_dump falló con código " + exitCode + ". Detalle: " + errorMsg);
            }
            
            byte[] sqlData = bos.toByteArray();
            if (sqlData.length == 0) {
                throw new RuntimeException("El archivo de backup generado está vacío.");
            }
            
            String timestamp = java.time.format.DateTimeFormatter.ofPattern("yyyyMMdd_HHmmss").format(LocalDateTime.now());
            String nombreArchivo = dbName + "_backup_" + timestamp + ".sql";
            
            BackupBD backup = new BackupBD();
            backup.setNombreArchivo(nombreArchivo);
            backup.setFechaCreacion(LocalDateTime.now());
            backup.setData(sqlData);
            
            backupBDRepository.save(backup);
            
            return sqlData;
        } catch (Exception e) {
            throw new RuntimeException("Error al generar la copia de seguridad: " + e.getMessage(), e);
        }
    }

    private String findPgDumpPath() {
        try {
            Process process = Runtime.getRuntime().exec(new String[]{"pg_dump", "--version"});
            int exitCode = process.waitFor();
            if (exitCode == 0) {
                return "pg_dump";
            }
        } catch (Exception e) {
            // Ignorar y probar rutas por defecto
        }

        File pgDir = new File("C:\\Program Files\\PostgreSQL");
        if (pgDir.exists() && pgDir.isDirectory()) {
            File[] versions = pgDir.listFiles();
            if (versions != null) {
                for (File version : versions) {
                    File pgDump = new File(version, "bin\\pg_dump.exe");
                    if (pgDump.exists() && pgDump.isFile()) {
                        return pgDump.getAbsolutePath();
                    }
                }
            }
        }

        return "pg_dump";
    }

    @Scheduled(cron = "0 0 2 * * *")
    public void backupProgramado() {
        log.info("[BACKUP] Iniciando copia de seguridad programada automática a las 2:00 AM...");
        try {
            byte[] backup = generarYGuardarBackup();
            log.info("[BACKUP] Copia de seguridad programada exitosa. Tamaño: {} bytes", backup.length);
        } catch (Exception e) {
            log.error("[BACKUP] Error en la copia de seguridad programada: {}", e.getMessage(), e);
        }
    }
}