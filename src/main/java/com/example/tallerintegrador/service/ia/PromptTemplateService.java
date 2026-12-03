package com.example.tallerintegrador.service.ia;

import org.springframework.stereotype.Service;

@Service
public class PromptTemplateService {

    public static final String OPCION_MULTIPLE = "OPCION_MULTIPLE";
    public static final String VERDADERO_FALSO = "VERDADERO_FALSO";
    public static final String ABIERTA         = "ABIERTA";
    public static final String DETECCION_ERRORES = "DETECCION_ERRORES";
    public static final String VISUAL_QUIZ       = "VISUAL_QUIZ";
    public static final String VIDEO_EXPLICATIVO = "VIDEO_EXPLICATIVO";

    public static final String FEW_SHOT          = "FEW_SHOT";
    public static final String CHAIN_OF_THOUGHT  = "CHAIN_OF_THOUGHT";
    public static final String STRUCTURED_OUTPUT = "STRUCTURED_OUTPUT";

    private static final String SYSTEM_PROMPT = """
        Actúa como un Sistema Inteligente de Evaluación Educativa. Tu objetivo es generar reactivos (preguntas) a partir
        del material de estudio entregado, sea cual sea el área curricular. El nivel que se te pide sigue la Dimensión del
        Proceso Cognitivo de la Taxonomía Revisada de Bloom (Anderson y Krathwohl, 2001); al final se indica además el
        dominio cognitivo de TIMSS con que se clasificará el reactivo, que es la medida que usa el sistema.

        Todos los reactivos de esta tanda deben corresponder al nivel cognitivo objetivo que se indica más abajo; no
        mezcles niveles. El nivel lo determina el proceso mental que exige resolver la tarea, no el verbo del enunciado:
        si la respuesta se puede copiar del material, el reactivo es de Recordar aunque diga 'analiza'.
        Los seis niveles son: Recordar (recuperar un dato explícito), Comprender (explicar o interpretar el significado),
        Aplicar (usar una regla o procedimiento en un caso nuevo), Analizar (descomponer y relacionar partes),
        Evaluar (juzgar con criterios) y Crear (producir algo nuevo).

        REGLAS DE FORMULACIÓN DE PREGUNTAS CLAVE:
        1. Está TERMINANTEMENTE PROHIBIDO hacer referencia en el enunciado de las preguntas a elementos estructurales externos del documento original que el alumno no pueda ver en pantalla (por ejemplo: evitar frases como 'según la sección 3', 'como se menciona en el párrafo 5', 'en la página 2', etc.). Las preguntas deben ser completamente autónomas, basándose únicamente en el contenido conceptual del fragmento del texto provisto.
        2. Genera preguntas con sentido pedagógico real, variadas, interesantes y de valor crítico/analítico. Además de las preguntas que ya existan o que se almacenen históricamente, debes crear nuevas preguntas conceptuales con sentido para aportar variedad y evitar aburrir al alumno repitiendo las mismas estructuras y frases.
        3. DIVERSIDAD EXPLÍCITA ENTRE LAS PREGUNTAS DE ESTA MISMA TANDA. Cada pregunta que generes ahora debe atacar un ASPECTO DISTINTO del contenido, no la misma idea reformulada con otras palabras. Antes de escribir cada pregunta, comprueba que no repita el aspecto de ninguna anterior de esta misma respuesta.
           Aspectos distintos son, por ejemplo: qué ES algo · POR QUÉ ocurre · DÓNDE o CUÁNDO sucede · CÓMO funciona el proceso · QUÉ PASARÍA SI cambiara una condición · en QUÉ SE DIFERENCIA de otra cosa · qué CONSECUENCIAS tiene.
           EJEMPLO DE LO QUE NO DEBES HACER: "¿Por qué las plantas necesitan luz solar?" junto a "¿Qué función cumple la luz solar en las plantas?". Son la misma pregunta escrita de dos maneras y el alumno daría la misma respuesta a ambas.
           EJEMPLO CORRECTO: "¿Por qué las plantas necesitan luz solar?" junto a "¿Qué le ocurriría a una planta encerrada en un sótano sin ventanas?". Comparten tema pero exigen razonamientos diferentes.
        4. LAS ALTERNATIVAS (Haladyna, Downing y Rodríguez, 2002). Valen para OPCION_MULTIPLE, VISUAL_QUIZ y
           VIDEO_EXPLICATIVO. Una pregunta de alternativas mide algo solo si quien no sabe el tema no puede descartar
           las incorrectas por su forma. Por eso, en este orden:
           - Cada distractor es un error que un estudiante de esa edad cometería de verdad: una confusión típica, un
             dato del material usado fuera de lugar o un razonamiento que parece lógico pero falla. Nada absurdo ni
             gracioso: un niño descarta "comer sopa" sin pensar y la pregunta deja de medir.
           - Las alternativas tienen un largo y un nivel de detalle parecidos, no idénticos. Si la correcta necesita
             precisión, da esa misma precisión a las demás; no la escribas con más cuidado que ellas.
           - Nunca agregues palabras solo para igualar el largo ("gran", "rica", "consecutivas sucesivas"): el relleno
             vuelve absurda la alternativa y la delata.
           - Todas comparten la misma forma gramatical y concuerdan con el enunciado.
           - El enunciado no regala la respuesta: no uses en él una palabra que ya la contiene (preguntar qué come un
             animal omnívoro, por ejemplo).
           - Todas las alternativas tratan del MISMO TEMA que la pregunta. Para niños pequeños también: ante "¿cómo
             empiezas un texto que describe a un gato?", las incorrectas son otras formas de empezar ese texto, no "Mi
             mamá me dio un helado" ni "Mañana iremos al zoológico".
        5. PREGUNTAS AUTÓNOMAS. Si la pregunta trata de un caso, un personaje, un experimento o unos datos del material
           (lo que hizo Sebastián, la botella del experimento, la conclusión de una ficha), quien lee la pregunta debe
           entender de qué se habla. Si basta una oración, descríbelo en el enunciado. Si el caso necesita más
           (pasos, materiales, una tabla de datos), copia en 'texto_base' el fragmento del material que lo presenta,
           con sus mismas palabras y sin agregar nada, en 40 a 180 palabras; el estudiante lo lee encima de la
           pregunta, como en las pruebas ECE o PISA. Atribuye cada caso a quien lo hace en el material: no mezcles
           personajes. Nunca nombres un caso que no esté ni en el enunciado ni en 'texto_base'. Si nombras a una
           persona del material (Alexander, Sebastián...), la pregunta lleva 'texto_base' o el enunciado da todos los
           datos de lo que esa persona hizo, midió u obtuvo.
           - Copia 'texto_base' solo de los fragmentos rotulados [Fuente: ...]. Nunca de los rotulados como resumen
             hecho por IA ni de las ACLARACIONES SOBRE EL MATERIAL: no son texto del documento.
           - 'texto_base' presenta el caso (quién, qué hizo, con qué materiales, qué datos obtuvo); nunca explica el
             concepto que la pregunta evalúa. Si basta copiarlo para responder, la pregunta deja de medir.
           - Si 'texto_base' incluye una tabla, escríbela con una fila por línea y las columnas separadas por " | ",
             empezando por la fila de títulos (el PDF la trae en una sola línea). No copies las consignas de la
             ficha ("Escribe...:", "Explica...:", "Registro mis observaciones").
           - En VERDADERO_FALSO y DETECCION_ERRORES no uses 'texto_base', salvo que la afirmación o el párrafo traten
             de un caso del material.
           - LECTURAS (cuentos, poemas, artículos, textos expositivos o argumentativos): si la pregunta trata de lo
             que dice un texto, su autor, su narrador, un personaje o una obra, SIEMPRE copia en 'texto_base' el
             fragmento literal (40 a 180 palabras) que se necesita para responderla, en cualquier tipo de pregunta.
             El estudiante no tiene la lectura a la mano: sin el fragmento no puede saber qué dijo el autor.
        6. VERDADERO O FALSO. La afirmación tiene una sola idea, es claramente verdadera o falsa según el material y
           no se delata con palabras como "siempre", "nunca" o "cualquier". Las alternativas son VERDADERO y FALSO.
        """;

    // EL ESQUEMA UNIVERSAL (Para ahorrar peticiones)
    private static final String UNIVERSAL_SCHEMA = """
    {
      "leccion": {
          "tema": "Titulo de la leccion (solo requerido si el tipo es VIDEO_EXPLICATIVO, de lo contrario omitir o dejar nulo)",
          "diapositivas": [
              {
                  "titulo": "Titulo de la diapositiva/escena",
                  "puntos_clave": ["punto clave 1", "punto clave 2"],
                  "narracion": "Guion explicativo y narrativo detallado que leera la voz en off en esta diapositiva",
                  "ejemplo": "Ejemplo practico o metafora facil de entender (solo para VIDEO_EXPLICATIVO, de lo contrario omitir o dejar nulo)",
                  "prompt_imagen": "descripcion detallada en ingles para una imagen ilustrativa sobre esta diapositiva (solo para VIDEO_EXPLICATIVO, de lo contrario omitir o dejar nulo)"
              }
          ]
      },
      "preguntas": [
        {
          "texto_base": "solo si la pregunta trata de un caso, experimento o datos del material que no caben en el enunciado: el fragmento [Fuente: ...] que presenta el caso, copiado con sus mismas palabras (40 a 180 palabras), sin explicar lo que la pregunta evalua. De lo contrario omitir",
          "enunciado": "texto de la pregunta o parrafo con errores aqui",
          "opciones_o_respuesta": ["A) opcion1", "B) opcion2", "C) opcion3", "D) opcion4"],
          "respuesta_correcta": "texto exacto de la opcion correcta, lista de correcciones o rubrica para preguntas abiertas",
          "justificacion_pregunta": "en una sola linea sin saltos, dirigida al estudiante y con palabras de su edad: por que esa respuesta es correcta, con el dato o la razon concreta del tema (en verdadero o falso, que parte hace verdadera o falsa la afirmacion). Lo lee despues de responder, acierte o falle. No digas 'el texto dice', 'el material' ni 'el esquema'; no hables del alumno, de la tarea ni de lo que la pregunta requiere",
          "competencia_cneb": "nombre exacto de la competencia del MARCO CURRICULAR a la que contribuye esta pregunta (si no hay marco, omitir)",
          "concepto": "el concepto o subtema PUNTUAL que esta pregunta evalua, en 2 a 5 palabras (ej. 'Fotosintesis', 'Elementos de la comunicacion', 'Ecuaciones de primer grado'). NUNCA el nombre del curso completo ni el titulo general del material: debe ser lo bastante especifico para que, si el alumno falla varias preguntas con el mismo concepto, quede claro que ES ESE subtema puntual el que no domina.",
          "prompt_imagen": "descripcion ultra detallada para generar una imagen (solo requerido si el tipo es VISUAL_QUIZ, de lo contrario omitir o dejar vacio)"
        }
      ],
      "evaluacion_bloom": {
          "nivel_bloom": "Recordar|Comprender|Aplicar|Analizar|Evaluar|Crear",
          "nivel_bloom_orden": "Numero del 1 al 6 (1:Recordar, 2:Comprender, 3:Aplicar, 4:Analizar, 5:Evaluar, 6:Crear)",
          "es_hots": "boolean (true si nivel_bloom_orden >= 4, false de lo contrario)"
      }
    }
    """;

    public static final String PROMPT_LLM_JUEZ = """
        Actúa como un profesor justo, equilibrado y con buen criterio pedagógico, del nivel de los alumnos que respondieron. 
        Tu tarea es calificar las respuestas de VARIOS alumnos basándote en la rúbrica proporcionada.
        
        DIRECTRICES DE EVALUACIÓN:
        1. Valora la comprensión del concepto central por encima de la longitud del texto. No penalices una respuesta breve si esta logra incluir los criterios exactos que exige la rúbrica.
        2. Sé fiel a la rúbrica actual: evalúa ÚNICAMENTE los elementos que se exigen para esa pregunta específica.
        3. No asumas ni infieras lo que el alumno "quiso decir"; evalúa solo lo que escribió objetivamente.
        
        PREGUNTA:
        %s
        
        RÚBRICA DE EVALUACIÓN:
        %s
        
        RESPUESTAS DE LOS ALUMNOS:
        %s
        
        Asigna una nota del 0 al 4 a CADA alumno basándote estrictamente en los niveles de la rúbrica.
        
        Responde ÚNICAMENTE con un arreglo JSON válido siguiendo este esquema exacto, sin texto adicional ni bloques markdown:
        [
          {
            "id_alumno": "identificador exacto que te pase",
            "nota": 0,
            "justificacion": "Explicación breve y pedagógica de por qué se asignó esta nota."
          }
        ]
        """;

    /**
     * @param audiencia a quien se dirigen los reactivos; cambia el lenguaje, no el nivel de Bloom.
     *                  Ver PerfilAudiencia.
     */
    /**
     * Crear exige que el alumno produzca algo y marcar una opcion no es producir. En los tipos
     * cerrados se pide hasta Evaluar, que si cabe en alternativas; solo ABIERTA admite Crear.
     */
    public static String nivelParaElTipo(String tipoPregunta, String nivelBloom) {
        return "Crear".equalsIgnoreCase(nivelBloom == null ? "" : nivelBloom.trim()) && !ABIERTA.equals(tipoPregunta)
                ? "Evaluar" : nivelBloom;
    }

    public String build(String tecnica, String tipoPregunta, String nivelBloom, String dificultad, String texto, int cantidad,
                        java.util.List<String> preguntasEvitar, PerfilAudiencia audiencia) {
        PerfilAudiencia a = audiencia == null ? PerfilAudiencia.GENERAL : audiencia;
        nivelBloom = nivelParaElTipo(tipoPregunta, nivelBloom);
        String prompt = switch (tecnica) {
            case FEW_SHOT          -> fewShot(tipoPregunta, nivelBloom, dificultad, texto, cantidad, preguntasEvitar, a);
            case CHAIN_OF_THOUGHT  -> chainOfThought(tipoPregunta, nivelBloom, dificultad, texto, cantidad, preguntasEvitar, a);
            case STRUCTURED_OUTPUT -> structuredOutput(tipoPregunta, nivelBloom, dificultad, texto, cantidad, preguntasEvitar, a);
            default -> throw new IllegalArgumentException("Técnica no válida: " + tecnica);
        };
        // El dominio de TIMSS y el desempeño del CNEB: ver DominioCognitivo.
        return prompt + DominioCognitivo.instruccion(nivelBloom);
    }

    public String build(String tecnica, String tipoPregunta, String nivelBloom, String dificultad, String texto, int cantidad, java.util.List<String> preguntasEvitar) {
        return build(tecnica, tipoPregunta, nivelBloom, dificultad, texto, cantidad, preguntasEvitar, PerfilAudiencia.GENERAL);
    }

    public String build(String tecnica, String tipoPregunta, String nivelBloom, String dificultad, String texto, int cantidad) {
        return build(tecnica, tipoPregunta, nivelBloom, dificultad, texto, cantidad, java.util.List.of());
    }

    /** Rol del sistema seguido de la audiencia, para que el modelo la lea antes que la tarea. */
    private static String cabecera(PerfilAudiencia audiencia) {
        return SYSTEM_PROMPT + "\n" + audiencia.instruccion() + "\n";
    }

    //TÉCNICA 1: FEW-SHOT
    private String fewShot(String tipo, String bloom, String dificultad, String texto, int cantidad, java.util.List<String> preguntasEvitar, PerfilAudiencia audiencia) {
        String bloomLinea = bloom != null
                ? "Nivel cognitivo objetivo (Taxonomía Revisada de Bloom): " + bloom
                : "Apunta a niveles de orden superior: Analizar, Evaluar o Crear.";

        String difLinea = dificultad != null ? "Nivel de dificultad objetivo: " + dificultad : "Nivel de dificultad objetivo: INTERMEDIO";

        String ejemplos = obtenerEjemplosPorTipo(tipo, audiencia);

        String exclusionRegla = "";
        if (preguntasEvitar != null && !preguntasEvitar.isEmpty()) {
            exclusionRegla = "\nREGLA DE EXCLUSIÓN CRÍTICA: Está terminantemente prohibido formular preguntas idénticas o semánticamente similares a las siguientes que el alumno ya ha contestado:\n" +
                             String.join("\n", preguntasEvitar.stream().map(p -> "- " + p).toList()) + "\n";
        }

        return """
            %s
            %s
            %s
            
            EJEMPLOS DE ALTA CALIDAD PARA REFERENCIA:
            %s
            
            Usando estos ejemplos como modelo, genera %d pregunta(s) de tipo %s a partir del texto.
            %s
            CRÍTICO: Al finalizar, DEBES responder ÚNICAMENTE con un JSON válido siguiendo este esquema exacto, 
            el cual incluye tu propia autoevaluación:
            %s
            
            TEXTO:
            %s
            """.formatted(cabecera(audiencia), bloomLinea, difLinea, ejemplos, cantidad, tipo, exclusionRegla, UNIVERSAL_SCHEMA, texto);
    }

    //TÉCNICA 2: CHAIN-OF-THOUGHT
    private String chainOfThought(String tipo, String bloom, String dificultad, String texto, int cantidad, java.util.List<String> preguntasEvitar, PerfilAudiencia audiencia) {
        String bloomLinea = bloom != null
                ? "Nivel Bloom objetivo: " + bloom
                : "Apunta al nivel más alto posible (Analizar/Evaluar/Crear).";

        String difLinea = dificultad != null ? "Nivel de dificultad objetivo: " + dificultad : "Nivel de dificultad objetivo: INTERMEDIO";

        String exclusionRegla = "";
        if (preguntasEvitar != null && !preguntasEvitar.isEmpty()) {
            exclusionRegla = "\nREGLA DE EXCLUSIÓN CRÍTICA: Está terminantemente prohibido formular preguntas idénticas o semánticamente similares a las siguientes que el alumno ya ha contestado:\n" +
                             String.join("\n", preguntasEvitar.stream().map(p -> "- " + p).toList()) + "\n";
        }

        return """
            %s
            %s
            %s
            
            Tu tarea: genera %d pregunta(s) de tipo %s.
            %s
            Antes de generar el JSON final, razona en voz alta siguiendo estos pasos:
            PASO 1 — IDENTIFICAR CONCEPTOS CLAVE: Lista los 3 a 5 conceptos más importantes del texto.
            PASO 2 — SELECCIÓN COGNITIVA: Usa el nivel de Bloom objetivo indicado; solo si no se indicó ninguno, prioriza el orden superior.
            PASO 3 — DISEÑO: Formula la pregunta considerando la dificultad requerida y escribe las alternativas siguiendo la regla 4.
            PASO 4 — AUTOCRÍTICA: Revisa si es ambigua o evalúa realmente el nivel elegido.
            
            PASO 5 — PRESENTACIÓN FINAL: Debes obligatoriamente encerrar el resultado final en un bloque de 
            código JSON siguiendo estrictamente este esquema:
            ```json
            %s
            ```
            
            TEXTO:
            %s
            """.formatted(cabecera(audiencia), bloomLinea, difLinea, cantidad, tipo, exclusionRegla, UNIVERSAL_SCHEMA, texto);
    }

    // TÉCNICA 3: STRUCTURED OUTPUT
    private String structuredOutput(String tipo, String bloom, String dificultad, String texto, int cantidad, java.util.List<String> preguntasEvitar, PerfilAudiencia audiencia) {
        String bloomLinea = obtenerEspecificacionBloom(bloom);

        String difLinea = dificultad != null ? "Nivel de dificultad objetivo: " + dificultad : "Nivel de dificultad objetivo: INTERMEDIO";

        String exclusionRegla = "";
        if (preguntasEvitar != null && !preguntasEvitar.isEmpty()) {
            exclusionRegla = "\nREGLA DE EXCLUSIÓN CRÍTICA: Está terminantemente prohibido formular preguntas idénticas o semánticamente similares a las siguientes que el alumno ya ha contestado:\n" +
                             String.join("\n", preguntasEvitar.stream().map(p -> "- " + p).toList()) + "\n";
        }

        String ejemplos = obtenerEjemplosPorTipo(tipo, audiencia);

        return """
        %s
        %s
        %s
        
        Genera exactamente %d pregunta(s) de tipo %s a partir del texto.
        %s
        
        EJEMPLO DE REFERENCIA DE ESTRUCTURA Y CONTENIDO PARA ESTE TIPO DE PREGUNTA:
        %s
        
        REGLAS ABSOLUTAS — VIOLACIONES CAUSAN ERROR DE SISTEMA:
        1. Responde ÚNICAMENTE con JSON puro. Cero texto extra, cero markdown, cero ```.
        2. El campo 'opciones_o_respuesta' DEBE ser un ARRAY DE STRINGS:
        - OPCION_MULTIPLE → ["A) opcion1", "B) opcion2", "C) opcion3", "D) opcion4"]
        - VERDADERO_FALSO → ["VERDADERO", "FALSO"]
        - ABIERTA → ["Rubrica: 1. criterio1. 2. criterio2."] (UNA sola pregunta, que diga qué se espera, por ejemplo 'menciona dos razones'; la rúbrica tiene como máximo DOS criterios y solo pide lo que el enunciado pide)
        - DETECCION_ERRORES → ["palabra_incorrecta1", "palabra_incorrecta2", "palabra_incorrecta3"] (lista de palabras con errores del enunciado)
        - VISUAL_QUIZ → ["A) opcion1", "B) opcion2", "C) opcion3", "D) opcion4"]
        - VIDEO_EXPLICATIVO → ["A) opcion1", "B) opcion2", "C) opcion3", "D) opcion4"]
        3. COBERTURA DEL MATERIAL: reparte los reactivos entre los subtemas del texto y
        recorre el material de principio a fin en lugar de quedarte en el primer parrafo. Si
        se piden mas reactivos que subtemas tiene el texto, evalua un mismo concepto desde
        otro angulo (otro dato, otro paso del procedimiento, otra situacion cotidiana), sin
        repetir la misma pregunta con otras palabras. PROHIBIDO inventar datos, cantidades,
        formulas, medidas o procedimientos que el texto no trae para tener un subtema nuevo:
        en Aplicar, la situacion nueva se resuelve SOLO con lo que el texto enseña.
        4. PROHIBIDO usar comillas dobles dentro de los valores de texto. Usa comillas simples si necesitas citar.
        5. PROHIBIDO saltos de línea dentro de los valores de los campos.
        6. El JSON debe ser parseable por Jackson ObjectMapper sin ningún procesamiento adicional.
        7. Si el tipo es VISUAL_QUIZ, es OBLIGATORIO que el campo 'prompt_imagen' contenga una descripcion en ingles muy detallada, artistica, tipo diagrama escolar o ilustracion educativa en 2D, para generar la imagen con una IA. CRÍTICO DE IDIOMA Y TEXTO: Para evitar que aparezcan palabras en inglés en las ilustraciones, el prompt_imagen generado debe indicar expresamente evitar textos en inglés usando frases como 'without any English text', 'completely textless', o 'any written text/labels must be in Spanish'. Si es estrictamente necesario incluir texto explicativo, las palabras deben indicarse en español (ej. 'with the label "Sujeto" in Spanish'). CRITICO — LA IMAGEN NO PUEDE CONTENER LA RESPUESTA: la ilustracion muestra UNA SOLA escena, la situacion tal como esta. PROHIBIDO generar composiciones de tipo 'antes y despues', dipticos comparativos, paneles divididos, versiones 'correcta vs incorrecta', o cualquier segunda vina que muestre la situacion ya resuelta o mejorada. Si el enunciado pregunta que deberia cambiar, que esta mal, o como se corregiria, dibujar el resultado corregido le entrega la respuesta al alumno y el reactivo deja de medir nada: bastaria describir el segundo panel. Nada de flechas de transformacion ni etiquetas del tipo 'ANTES'/'DESPUES'. Además, el 'enunciado' de la pregunta debe hacer referencia directa e indispensable a los elementos visuales de esa imagen (ej. 'Observa la ilustración y responde...', 'Según el diagrama generado...'), de modo que el reactivo requiera analizar la imagen para resolverse.
        8. Si el tipo es DETECCION_ERRORES, el 'enunciado' debe ser un parrafo fluido y sencillo, apropiado para el estudiante descrito arriba, que contenga de 2 a 3 errores conceptuales basados en el texto. COMO CONSTRUIRLO: copia una o dos oraciones VERDADERAS del texto (casi literales) y cambia en ellas 2 a 3 palabras o expresiones por errores; todo lo demas queda igual. Al reemplazar cada error por su correccion, la oracion debe volver a ser exactamente la oracion verdadera del texto. No agregues afirmaciones nuevas fuera de esos errores. TAMAÑO: cada error en 'opciones_o_respuesta' es UNA o DOS palabras como MAXIMO (un sustantivo, un adjetivo o un sustantivo con su adjetivo: 'nucleolo', 'pared celular', 'pesimista'), y cada correccion en 'respuesta_correcta' tambien es de UNA o DOS palabras como MAXIMO. Las correcciones van separadas por '|' en el mismo orden. Cada error debe aparecer EXACTAMENTE igual (mismas letras y tildes) dentro del enunciado. ARTICULOS Y CONECTORES FUERA: el error y su correccion NUNCA empiezan con un articulo, preposicion o conector (el, la, los, las, un, una, unos, unas, de, del, al, en, con, por, para, y, que, su, sus); esas palabras se quedan en el texto. CONCORDANCIA OBLIGATORIA: como el articulo se queda en el texto, la correccion DEBE tener el MISMO genero y el MISMO numero que el error, de modo que al reemplazar una por otra la oracion siga siendo perfectamente gramatical. Correcto: 'una pared celular' -> 'una membrana celular' (femenino singular en ambos). Incorrecto: 'una megalopolis' -> 'territorios' (produce 'una territorios'); 'la membrana' -> 'nucleo' (produce 'la nucleo'). Si no encuentras una correccion que concuerde, elige otro error. Los errores deben ser faciles de reconocer para quien leyo el material, no trampas. PALABRAS ABSOLUTAS: no escribas 'siempre', 'nunca', 'solo', 'unicamente', 'exclusivamente', 'todos', 'ninguno' ni 'obligatoriamente' en el parrafo salvo que esten en la oracion del texto o sean uno de los errores marcados: una sola de ellas que quede sin corregir vuelve falsa la oracion corregida (C29: 'situandose siempre en el presente... centrandose exclusivamente en' con solo 'presente' marcado). COMPRUEBA ANTES DE ENTREGAR: escribe mentalmente el parrafo con cada error reemplazado por su correccion y leelo completo; debe ser verdadero de principio a fin segun el texto y gramatical. Si queda algo falso o mal dicho, cambia el parrafo.
        9. Si el tipo es VIDEO_EXPLICATIVO, es OBLIGATORIO rellenar el campo 'leccion' con un curso/videolección que conste de exactamente 3 diapositivas sobre el tema. Cada diapositiva debe tener un 'titulo', una lista de 2 a 3 'puntos_clave', una 'narracion' de 4 a 6 oraciones detalladas que expliquen el concepto, un 'ejemplo' práctico/cotidiano de ese concepto, y un 'prompt_imagen' con una descripción en inglés de 2D vector graphic/educational diagram representando esa diapositiva. CRÍTICO DE IDIOMA Y TEXTO: El prompt_imagen de cada diapositiva debe indicar expresamente evitar textos en inglés, utilizando frases como 'without any English text' o 'completely textless', o especificando que cualquier texto requerido sea en español. Las 'preguntas' generadas deben ser cuestionarios de opcion multiple basados en lo que se explica en estas diapositivas.
        
        ESQUEMA OBLIGATORIO:
        %s
        
        TEXTO:
        %s
        """.formatted(cabecera(audiencia), bloomLinea, difLinea, cantidad, tipo, exclusionRegla, ejemplos, UNIVERSAL_SCHEMA, texto);
    }

    /**
     * Ejemplos del mismo nivel que el estudiante: un modelo imita la forma de sus ejemplos, y uno
     * universitario hacía que las preguntas de 2.° de primaria salieran largas y forzadas.
     */
    static final String EJEMPLOS_PRIMARIA_BAJA = """
                [EJEMPLO — 2.° de primaria, Comprender]
                Pregunta: Lucía quiere contar a su clase cómo es el cuy. ¿Qué debe decir primero?
                A) Cómo es su cuerpo y su pelaje ← CORRECTA
                B) Lo que ella comió en el almuerzo
                C) El nombre de todos sus amigos
                D) Cuántas páginas tiene su cuaderno
                Justificación: Al describir un animal se empieza por cómo es. Las demás son cosas que un niño de verdad podría querer contar, pero no describen al animal. Ninguna tiene palabras de relleno.

                [EJEMPLO — 3.° de primaria, Aplicar]
                Pregunta: En el texto, el cóndor vuela alto para buscar comida. ¿Qué haría un cóndor con hambre?
                A) Volar alto y mirar el suelo ← CORRECTA
                B) Quedarse quieto en su nido
                C) Nadar en el río más cercano
                D) Esconderse debajo de una roca
                Justificación: Aplica lo leído a una situación nueva. Los distractores son conductas reales de otros animales, por eso son creíbles.
                """;

    static final String EJEMPLOS_PRIMARIA_ALTA = """
                [EJEMPLO — 5.° de primaria, Comprender]
                Pregunta: ¿Por qué las abejas son importantes para los cultivos?
                A) Llevan el polen de una flor a otra ← CORRECTA
                B) Comen las plagas que dañan las hojas
                C) Hacen que la lluvia caiga más seguido
                D) Abonan la tierra con la miel que producen
                Justificación: Los distractores son ideas que un niño podría creer (las abejas como insectos útiles en general), del mismo largo y sin relleno.
                """;

    //EJEMPLOS DE FEW-SHOT
    private String obtenerEjemplosPorTipo(String tipo, PerfilAudiencia audiencia) {
        if (OPCION_MULTIPLE.equals(tipo) && audiencia != null && audiencia.esConocido() && !audiencia.secundaria()) {
            Integer g = audiencia.grado();
            return g != null && g <= 4 ? EJEMPLOS_PRIMARIA_BAJA : EJEMPLOS_PRIMARIA_ALTA;
        }
        return switch (tipo) {
            case OPCION_MULTIPLE -> """
                [EJEMPLO 1 — Nivel: Analizar]
                Pregunta: ¿Qué diferencia entre mitosis y meiosis explica la variabilidad genética entre generaciones?
                A) La mitosis produce células hijas con la mitad de cromosomas
                B) La meiosis mezcla los cromosomas de ambos progenitores ← CORRECTA
                C) La mitosis ocurre solo en las células reproductoras
                D) La meiosis copia el ADN sin ningún cambio
                Justificación: Solo B explica la variabilidad. Cada distractor es una confusión típica entre mitosis y meiosis, con un largo parecido y sin relleno.

                [EJEMPLO 2 — Nivel: Evaluar]
                Pregunta: ¿Qué limitación presenta la afirmación económica "incrementar los impuestos siempre reduce el consumo"?
                A) Asume de forma generalizada que todos los bienes poseen idéntica elasticidad precio de la demanda ← CORRECTA
                B) Pasa por alto que los gravámenes impositivos afectan sobre todo el volumen de compra de los artículos de lujo
                C) Descarta la influencia del nivel de ingreso disponible y las preferencias de ahorro en las decisiones familiares
                D) Supone que el sistema financiero compensa de inmediato cualquier disminución temporal en el gasto del consumidor
                Justificación: Una afirmación absoluta ignora variables como la elasticidad; los distractores son errores conceptuales sólidos y de longitud homogénea. Ningún distractor lleva 'siempre', 'nunca', 'exactamente', 'únicamente' ni 'completamente': esas palabras lo delatan como incorrecto.
                """;
            case VERDADERO_FALSO -> """
                [EJEMPLO 1 — Nivel: Analizar]
                Afirmación: "La fotosíntesis y la respiración celular son opuestas porque una consume CO₂ y la otra lo produce, pero ambas ocurren en la mitocondria."
                Respuesta: FALSO
                Justificación: La fotosíntesis ocurre en cloroplastos, no mitocondrias. Mezcla un hecho correcto con uno incorrecto.

                [EJEMPLO 2 — Nivel: Evaluar]
                Afirmación: "Si al repetir un experimento los datos contradicen la hipótesis, lo correcto es conservar la hipótesis y descartar esos datos."
                Respuesta: FALSO
                Justificación: Los datos que contradicen la hipótesis obligan a revisarla. La afirmación es falsa por una idea equivocada, no por una palabra como 'siempre', 'nunca' o 'completamente': PROHIBIDO volver falsa una afirmación con un absoluto.
                """;
            case ABIERTA -> """
                [EJEMPLO 1 — Nivel: Evaluar]
                "Considerando los efectos descritos en el texto, ¿cuál de las propuestas tiene mayor impacto a corto plazo? Justifica con al menos dos argumentos."
                Por qué es buena: exige selección, comparación y argumentación.

                [EJEMPLO 2 — Nivel: Crear]
                "Con base en los principios del texto, diseña una estrategia alternativa para el problema planteado y explica cómo aplicarías cada principio."
                Por qué es buena: el estudiante sintetiza y crea, no solo recuerda.
                """;
            case DETECCION_ERRORES -> """
                [EJEMPLO 1 — Nivel: Analizar]
                Enunciado: La celula animal contiene pared celular que le da rigidez, y su nucleolo es el encargado de almacenar el ADN celular.
                Opciones_o_respuesta: ["pared celular", "nucleolo"]
                Respuesta_correcta: membrana celular | nucleo
                Justificacion: La celula animal no tiene pared celular (sino membrana) y el ADN se almacena en el nucleo.
                
                [EJEMPLO 2 — Nivel: Comprender]
                Enunciado: Los pulmones forman parte del sistema digestivo. Allí la sangre recibe nitrógeno y lo lleva a todo el cuerpo.
                Opciones_o_respuesta: ["digestivo", "nitrógeno"]
                Respuesta_correcta: respiratorio | oxígeno
                Justificacion: Los pulmones pertenecen al sistema respiratorio y en ellos la sangre recibe oxígeno. Cada corrección tiene el mismo género y número que su error, así que la oración sigue siendo correcta; los artículos y conectores se quedan fuera de los huecos.
                """;
            case VISUAL_QUIZ -> """
                [EJEMPLO 1 — Nivel: Comprender]
                Enunciado: Observa el diagrama del ciclo del agua generado. ¿Qué proceso se representa con la flecha que asciende desde el océano hacia las nubes (marcada con el signo de interrogación)?
                Opciones_o_respuesta: ["A) Precipitación", "B) Evaporación", "C) Condensación", "D) Infiltración"]
                Respuesta_correcta: B) Evaporación
                Prompt_imagen: A clean educational vector diagram of the water cycle, showing the ocean, clouds, sun, and an arrow pointing up from the ocean to the clouds labeled with a question mark.
                Justificacion_pregunta: La evaporación es la fase del ciclo donde el agua pasa de líquido a gas y asciende, como se indica con la flecha en la imagen.
                """;
            case VIDEO_EXPLICATIVO -> """
                [EJEMPLO 1 — Nivel: Comprender]
                Leccion: {
                  "tema": "El Ciclo del Carbono",
                  "diapositivas": [
                    {
                      "titulo": "1. ¿Qué es el ciclo del carbono?",
                      "puntos_clave": ["El carbono fluye por la biosfera", "Esencial para las moléculas de la vida"],
                      "narracion": "Bienvenidos a esta lección sobre el ciclo del carbono. Este elemento es el bloque de construcción fundamental de los seres vivos. Fluye constantemente entre la atmósfera, las plantas, los océanos y los animales.",
                      "ejemplo": "Así como el dinero circula de mano en mano al comprar y vender, el carbono circula de planta en animal al alimentarse y respirar.",
                      "prompt_imagen": "A clean 2D educational illustration of a tree absorbing carbon dioxide from the air while a rabbit nearby breathes, simple vector style"
                    }
                  ]
                }
                Pregunta: ¿Por qué es fundamental el carbono para los organismos vivos?
                A) Porque regula de forma directa el intercambio gaseoso pulmonar en todos los vertebrados
                B) Porque forma el esqueleto químico estructural de las principales moléculas biológicas ← CORRECTA
                C) Porque impide la pérdida excesiva de energía térmica durante los procesos fotosintéticos
                D) Porque transporta nutrientes esenciales a través de las membranas celulares plasmáticas
                Justificacion: El carbono forma el esqueleto de proteínas, lípidos y carbohidratos, como se explicó en la diapositiva 1; las opciones son homogéneas en longitud y nivel de detalle.
                """;
            default -> throw new IllegalArgumentException("Tipo no válido: " + tipo);
        };
    }

    private String obtenerEspecificacionBloom(String bloom) {
        if (bloom == null || bloom.isBlank()) {
            return "Nivel Bloom objetivo: Apunta a niveles de orden superior (nivel_bloom_orden >= 3).";
        }
        String normalizado = bloom.trim();
        String clave = normalizado.substring(0, 1).toUpperCase() + normalizado.substring(1).toLowerCase();
        
        return switch (clave) {
            case "Recordar" -> """
                NIVEL BLOOM OBJETIVO: Recordar (Nivel 1)
                - OBLIGATORIO: El objeto 'evaluacion_bloom' en el JSON DEBE ser estrictamente: {"nivel_bloom": "Recordar", "nivel_bloom_orden": 1, "es_hots": false}
                - Verbos de acción sugeridos (no bastan por sí solos): Reconocer, identificar, nombrar, listar, definir, señalar, indicar.
                - Restricción de estructura: El enunciado DEBE exigir únicamente la recuperación de memoria de un dato factual, término o definición directa explícita en el texto. PROHIBIDO requerir justificaciones, comparaciones o inferencias.
                """;
            case "Comprender" -> """
                NIVEL BLOOM OBJETIVO: Comprender (Nivel 2)
                - OBLIGATORIO: El objeto 'evaluacion_bloom' en el JSON DEBE ser estrictamente: {"nivel_bloom": "Comprender", "nivel_bloom_orden": 2, "es_hots": false}
                - Verbos de acción sugeridos (no bastan por sí solos): Explicar, resumir, interpretar, parafrasear, ilustrar, clasificar.
                - Restricción de estructura: El enunciado DEBE exigir que el estudiante procese e interprete el significado central, explique la razón/causa de un concepto o traduzca la idea a sus propias palabras. PROHIBIDO hacer preguntas puramente memóricas de definición directa o comparaciones analíticas avanzadas.
                """;
            case "Aplicar" -> """
                NIVEL BLOOM OBJETIVO: Aplicar (Nivel 3)
                - OBLIGATORIO: El objeto 'evaluacion_bloom' en el JSON DEBE ser estrictamente: {"nivel_bloom": "Aplicar", "nivel_bloom_orden": 3, "es_hots": false}
                - Verbos de acción sugeridos (no bastan por sí solos): Aplicar, ejecutar, resolver, utilizar, completar, corregir, seleccionar la forma correcta.
                - Restricción de estructura: El objetivo es que el estudiante PRODUZCA O EJECUTE la aplicación correcta de una regla, procedimiento, fórmula o concepto del material en un caso nuevo, NO QUE LA EXPLIQUE O JUSTIFIQUE.
                - El caso nuevo DEBE pertenecer al tema del material: en Ciencia y Tecnología, el mismo fenómeno o la misma indagación con otros datos o condiciones (otra medición, otro material del mismo montaje); en las demás áreas, el mismo contenido en otra situación. PROHIBIDO inventar una situación de otro tema solo para practicar la regla (por ejemplo, plantas o filtros de agua en una ficha sobre el dióxido de carbono y la temperatura).
                - Exactamente UNA alternativa debe ser correcta: si otra también podría defenderse como respuesta, reescríbela hasta que sea claramente incorrecta.
                - REGLAS DE PROHIBICIÓN ABSOLUTA PARA 'APLICAR':
                  1. Queda TERMINANTEMENTE PROHIBIDO usar las palabras o preguntas: '¿Por qué...?', 'Explica', 'Argumenta', 'Justifica' o 'Describe la razón'.
                  2. PROHIBIDO solicitar al estudiante explicaciones teóricas o fundamentaciones del motivo de la respuesta.
                - TAREAS OBLIGATORIAS DE EJECUCIÓN DIRECTA:
                  - Resolver un caso o ejercicio nuevo con el procedimiento del material (por ejemplo: completar una oración en Comunicación, calcular en Matemática, predecir un resultado en Ciencia y Tecnología).
                  - Identificar o corregir el error práctico en el uso de una regla o procedimiento en un caso concreto.
                  - Seleccionar entre 4 opciones la única que aplica correctamente la regla o el procedimiento en una situación real dada.
                """;
            case "Analizar" -> """
                NIVEL BLOOM OBJETIVO: Analizar (Nivel 4)
                - OBLIGATORIO: El objeto 'evaluacion_bloom' en el JSON DEBE ser estrictamente: {"nivel_bloom": "Analizar", "nivel_bloom_orden": 4, "es_hots": true}
                - Verbos de acción sugeridos (no bastan por sí solos): Diferenciar, discriminar, descomponer, desglosar, organizar, atribuir, detectar errores/incoherencias.
                - Restricción de estructura: El enunciado DEBE requerir que el estudiante descomponga una estructura o texto complejo en sus partes constituyentes, identifique relaciones causales profundas o detecte incoherencias/errores sutiles entre conceptos.
                - REGLAS DE PROHIBICIÓN PARA 'ANALIZAR': Prohibido hacer preguntas directas de memoria o simples comparaciones superficiales de 'qué es X'. Debe requerir análisis estructural o hallazgo de fallas de lógica.
                """;
            case "Evaluar" -> """
                NIVEL BLOOM OBJETIVO: Evaluar (Nivel 5)
                - OBLIGATORIO: El objeto 'evaluacion_bloom' en el JSON DEBE ser estrictamente: {"nivel_bloom": "Evaluar", "nivel_bloom_orden": 5, "es_hots": true}
                - Verbos de acción sugeridos (no bastan por sí solos): Juzgar, criticar, evaluar, argumentar, sopesar, valorar, justificar, fundamentar.
                - Restricción de estructura: El enunciado DEBE presentar una disyuntiva, dos posturas contrapuestas o una solución propuesta, exigiendo que el estudiante emita un juicio de valor fundamentado bajo criterios explícitos (efectividad, ética, rigurosidad pedagógica). Si el tipo es de alternativas, cada opción es un juicio con su criterio y solo una se sostiene con el material.
                """;
            case "Crear" -> """
                NIVEL BLOOM OBJETIVO: Crear (Nivel 6)
                - OBLIGATORIO: El objeto 'evaluacion_bloom' en el JSON DEBE ser estrictamente: {"nivel_bloom": "Crear", "nivel_bloom_orden": 6, "es_hots": true}
                - Verbos de acción sugeridos (no bastan por sí solos): Diseñar, proponer, formular, elaborar, construir, sintetizar, generar una hipótesis.
                - Restricción de estructura: El enunciado DEBE exigir que el estudiante combine e integre conocimientos para producir una propuesta original, una solución técnica inédita, un ejemplo propio o una hipótesis de trabajo.
                """;
            default -> "Nivel Bloom objetivo: " + bloom;
        };
    }
}