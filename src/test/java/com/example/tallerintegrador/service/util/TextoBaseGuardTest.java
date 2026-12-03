package com.example.tallerintegrador.service.util;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Algunas preguntas de la corrida C5 nombraban a Sebastián o a Alexander sin describir su
 * experimento. El texto base trae ese fragmento de la ficha; esta guarda impide que el modelo lo
 * invente o pegue media ficha.
 */
class TextoBaseGuardTest {

    private static final String FICHA = """
            Sebastián es un estudiante de una escuela secundaria con residencia y él quiere comprobar la
            siguiente hipótesis referente a la transmisión del calor en cuerpos sólidos. Si la varilla está
            hecha de metal, entonces transmitirá el calor en menos tiempo que las elaboradas de otros materiales.
            Él busca los siguientes materiales: 3 varillas o listones de similar tamaño y diferentes materiales
            (1 de aluminio, 1 de vidrio y 1 de madera), un poco de mantequilla o margarina en estado sólido,
            3 canicas o bolitas de cabello, reloj con cronómetro y agua muy caliente.
            Espera un rato hasta que se empiece a derretir la mantequilla y caigan las canicas o bolitas.
            Toma el tiempo que demoró en caer cada una.
            """;

    private static Map<String, Object> reactivo(Object textoBase) {
        Map<String, Object> r = new LinkedHashMap<>();
        r.put("texto_base", textoBase);
        r.put("enunciado", "¿Qué representa la variable independiente en el experimento que hizo Sebastián?");
        return r;
    }

    @Test
    @DisplayName("Un fragmento copiado de la ficha se conserva, aunque cambien tildes y signos")
    void conservaUnFragmentoDelMaterial() {
        var r = reactivo("Sebastian quiere comprobar la siguiente hipotesis referente a la transmision del calor en cuerpos "
                + "solidos: si la varilla esta hecha de metal, entonces transmitira el calor en menos tiempo que las "
                + "elaboradas de otros materiales.\n  Toma el tiempo que demoró en caer cada una.");
        var v = TextoBaseGuard.depurar(r, FICHA);
        assertTrue(v.conservado(), v.motivo());
        assertTrue(r.get("texto_base").toString().contains("\nToma el tiempo"), "conserva los saltos de línea, sin sangría");
    }

    @Test
    @DisplayName("Un caso redactado por el modelo, que no está en la ficha, se quita")
    void quitaUnCasoInventado() {
        var r = reactivo("Sebastián calentó una olla de cobre en la cocina de su abuela y midió con un termómetro "
                + "digital cuánto tardaba el mango en quemarle la mano durante la cena.");
        var v = TextoBaseGuard.depurar(r, FICHA);
        assertFalse(v.conservado());
        assertFalse(r.containsKey("texto_base"));
        assertTrue(v.motivo().contains("no sale del material"));
    }

    @Test
    @DisplayName("Vacío, muy corto o demasiado largo: se quita el campo y la pregunta sigue")
    void quitaLoQueNoEsUnEstimulo() {
        assertFalse(TextoBaseGuard.depurar(reactivo("   "), FICHA).conservado());
        assertFalse(TextoBaseGuard.depurar(reactivo(null), FICHA).conservado());
        assertFalse(TextoBaseGuard.depurar(reactivo("Sebastián es un estudiante"), FICHA).conservado());
        String largo = (FICHA + " ").repeat(3);
        var r = reactivo(largo);
        assertTrue(largo.length() > TextoBaseGuard.MAX_CARACTERES);
        assertFalse(TextoBaseGuard.depurar(r, largo).conservado());
        assertEquals("¿Qué representa la variable independiente en el experimento que hizo Sebastián?", r.get("enunciado"));
    }

    @Test
    @DisplayName("Sin material no hay con qué comprobarlo: se quita")
    void sinMaterialSeQuita() {
        assertFalse(TextoBaseGuard.depurar(reactivo("Sebastián es un estudiante de una escuela secundaria con residencia"), null).conservado());
    }

    @Test
    @DisplayName("En el lote solo se tocan las preguntas que traen texto base")
    void depuraElLote() {
        Map<String, Object> sinCampo = new LinkedHashMap<>(Map.of("enunciado", "¿Qué es la conducción?"));
        List<Object> lote = new ArrayList<>(List.of(
                reactivo("Él busca los siguientes materiales: 3 varillas o listones de similar tamaño y diferentes materiales"),
                reactivo("Un caso que el modelo se inventó por completo para esta pregunta de ciencias"),
                sinCampo));
        assertEquals(1, TextoBaseGuard.depurarLote(lote, FICHA));
        assertTrue(((Map<?, ?>) lote.get(0)).containsKey("texto_base"));
        assertFalse(((Map<?, ?>) lote.get(1)).containsKey("texto_base"));
        assertEquals(Map.of("enunciado", "¿Qué es la conducción?"), sinCampo);
    }

    private static final String CONTEXTO_CON_RESUMEN = "ACLARACIONES SOBRE EL MATERIAL (mandan sobre el texto que sigue):\n"
            + "- Sobre «conclusión», el material se contradice: los datos muestran que la temperatura sube, pero el texto afirma que Alexander concluye que la hipótesis no es válida.\n\n"
            + TextoBaseGuard.ROTULO_FUENTE + " ficha.pdf]\nEn la escuela de Nicolás se ha organizado una muestra. Luego, Alexander coloca el termómetro "
            + "dentro de la botella 1 y la asegura con plastilina, dejando un espacio para la entrada de la cañita."
            + TextoBaseGuard.SEPARADOR
            + TextoBaseGuard.ROTULO_RESUMEN + " ficha.pdf]\nEste documento presenta una guía pedagógica diseñada para que los estudiantes indaguen sobre el calor.";

    @Test
    @DisplayName("Solo vale el texto del documento: ni las aclaraciones del mapa ni los resúmenes hechos por IA (corrida C6)")
    void soloElTextoDelDocumento() {
        String literal = TextoBaseGuard.soloLiteral(CONTEXTO_CON_RESUMEN);
        assertTrue(literal.contains("Alexander coloca el termómetro"));
        assertFalse(literal.contains("guía pedagógica"));
        assertFalse(literal.contains("ACLARACIONES"));

        var deResumen = reactivo("Este documento presenta una guía pedagógica diseñada para que los estudiantes indaguen sobre el calor.");
        assertFalse(TextoBaseGuard.depurar(deResumen, CONTEXTO_CON_RESUMEN).conservado());
        var deAclaracion = reactivo("El material se contradice: los datos muestran que la temperatura sube, pero el texto afirma que Alexander concluye que la hipótesis no es válida.");
        assertFalse(TextoBaseGuard.depurar(deAclaracion, CONTEXTO_CON_RESUMEN).conservado());
        var deLaFicha = reactivo("Alexander coloca el termómetro dentro de la botella 1 y la asegura con plastilina, dejando un espacio para la entrada de la cañita.");
        assertTrue(TextoBaseGuard.depurar(deLaFicha, CONTEXTO_CON_RESUMEN).conservado());
        // Un material sin rótulos (otras vías de generación) se toma entero.
        assertEquals(FICHA, TextoBaseGuard.soloLiteral(FICHA));
    }

    @Test
    @DisplayName("Reconoce a las personas del documento y no las palabras que solo van con mayúscula al inicio")
    void nombresDelMaterial() {
        var nombres = TextoBaseGuard.nombresDelMaterial(CONTEXTO_CON_RESUMEN);
        assertTrue(nombres.containsAll(java.util.Set.of("Nicolás", "Alexander")), nombres.toString());
        assertFalse(nombres.contains("Luego"));
        assertFalse(nombres.contains("Este"));
        // Viene de un resumen hecho por IA: no cuenta como texto del documento.
        assertFalse(nombres.contains("Este") || nombres.contains("ACLARACIONES"));
    }

    @Test
    @DisplayName("Una pregunta que nombra a Alexander sin texto base queda señalada; con texto base, no")
    void casosSinTextoBase() {
        var nombres = TextoBaseGuard.nombresDelMaterial(CONTEXTO_CON_RESUMEN);
        Map<String, Object> sinTexto = new LinkedHashMap<>(Map.of("enunciado", "El cambio de temperatura que Alexander anotó cada 5 minutos se debe al gas."));
        assertEquals(List.of("Alexander"), TextoBaseGuard.casosSinTextoBase(sinTexto, nombres));
        sinTexto.put("texto_base", "Alexander coloca el termómetro dentro de la botella 1.");
        assertEquals(List.of(), TextoBaseGuard.casosSinTextoBase(sinTexto, nombres));
        assertEquals(List.of(), TextoBaseGuard.casosSinTextoBase(Map.of("enunciado", "¿Qué es la conducción?"), nombres));
    }

    private static final String FICHA_2 = TextoBaseGuard.ROTULO_FUENTE + " ficha.pdf]\nObservo un ejemplo parecido a la indagación que voy a desarrollar.\n"
            + "Alexander es un estudiante del segundo año de una escuela de secundaria. Él quiere comprobar la\nsiguiente hipótesis: "
            + "si aumenta la concentración de dióxido de carbono, entonces se incrementará la temperatura ambiental. "
            + "Él busca los siguientes materiales: vinagre, 2 botellas de plástico y bicarbonato de sodio."
            + TextoBaseGuard.SEPARADOR + TextoBaseGuard.ROTULO_FUENTE + " ficha.pdf]\n¿A qué conclusión puede llegar Alexander luego de "
            + "analizar los resultados? Llega a la conclusión de que la hipótesis no es válida. Luego, Alexander elabora un tríptico.";

    @Test
    @DisplayName("El pasaje que presenta el caso empieza en la oración donde aparece la persona, no en la conclusión")
    void presentacionDelCaso() {
        String p = TextoBaseGuard.presentacionDe("Alexander", TextoBaseGuard.soloLiteral(FICHA_2));
        assertTrue(p.startsWith("Alexander es un estudiante del segundo año"), p);
        assertTrue(p.endsWith("bicarbonato de sodio."), p);
        assertFalse(p.contains("no es válida"));
        assertFalse(p.contains("Fuente"));
        assertEquals("", TextoBaseGuard.presentacionDe("Sebastián", FICHA_2));
        // Una comparación de paso no presenta el caso (corrida C8).
        assertEquals("", TextoBaseGuard.presentacionDe("Alexander", "[Fuente: f.pdf]\nAsí como Alexander, después de registrar los datos, "
                + "es importante analizarlos y comparar la hipótesis con ellos."));
    }

    @Test
    @DisplayName("Las preguntas que nombran a la persona sin texto base lo reciben, marcado como automático")
    void completaLosCasos() {
        Map<String, Object> nombra = new LinkedHashMap<>(Map.of("enunciado", "La hipótesis de Alexander es válida porque la temperatura subió."));
        Map<String, Object> conTexto = new LinkedHashMap<>(Map.of("enunciado", "¿Qué hizo Alexander?", "texto_base", "Ya traía su texto."));
        Map<String, Object> concepto = new LinkedHashMap<>(Map.of("enunciado", "¿Qué es el efecto invernadero?"));
        List<Object> lote = new ArrayList<>(List.of(nombra, conTexto, concepto));

        assertEquals(1, TextoBaseGuard.completarCasos(lote, FICHA_2));
        assertTrue(nombra.get("texto_base").toString().startsWith("Alexander es un estudiante"));
        assertEquals(true, nombra.get(TextoBaseGuard.CAMPO_AUTOMATICO));
        assertEquals("Ya traía su texto.", conTexto.get("texto_base"));
        assertFalse(concepto.containsKey("texto_base"));
    }

    @Test
    @DisplayName("L1: las preguntas sobre 'el autor' o 'el narrador' reciben el fragmento de la lectura más parecido")
    void completaLasPreguntasDeLectura() {
        String lectura = "[Fuente: comunicacion2.pdf]\nJulio Verne escribió muchas novelas de viajes. "
                + "En sus obras imaginó submarinos, viajes a la Luna y máquinas voladoras. "
                + "El narrador observa manchas oscuras en el Sol y piensa que crecen día a día hasta apagarlo. "
                + "Teme que el Sol se convierta algún día en un cuerpo opaco, como los planetas. "
                + "Después baja suavemente sobre una montaña y siente un gran regocijo.";
        Map<String, Object> autor = new LinkedHashMap<>(Map.of("enunciado", "El narrador ve manchas en el Sol. ¿Qué cree que son esas manchas oscuras?"));
        Map<String, Object> concepto = new LinkedHashMap<>(Map.of("enunciado", "¿Qué es la ciencia ficción?"));
        List<Object> lote = new ArrayList<>(List.of(autor, concepto));

        assertEquals(1, TextoBaseGuard.completarCasos(lote, lectura));
        assertTrue(autor.get("texto_base").toString().contains("manchas oscuras en el Sol"), autor.get("texto_base").toString());
        assertFalse(concepto.containsKey("texto_base"));
        // Sin palabras en común con la lectura, no se agrega nada: decide el Lector del alumno.
        assertEquals("", TextoBaseGuard.pasajeMasCercano("¿Qué opina el autor del fútbol?", lectura));
    }

    @Test
    @DisplayName("C27: el fragmento de lectura sale sin cabeceras del PDF ni consignas de la ficha")
    void fragmentoSinRuidoNiConsignas() {
        String lectura = "[Fuente: 4_secundaria.pdf]\n6. En el texto, se aprecia que la cantante se ama tal como es, "
                + "incluso sus defectos. ¿Qué nos quiere decir con esto? Explícalo en tu cuaderno. "
                + "Fichas de Aprendizaje de Comu 4 Sec.indd 9 9/6/24 6:39 PM 10 Ficha 1 4.° grado de secundaria "
                + "Amo como soy, amo mi nariz aguileña y amo mis defectos, así nací y no voy a cambiar. "
                + "¿Cuáles son tus mayores obstáculos? Yo creo que el mayor obstáculo fue la timidez.";

        String pasaje = TextoBaseGuard.pasajeMasCercano("¿Qué quiere expresar la cantante cuando dice que ama su nariz aguileña y sus defectos?", lectura);

        assertTrue(pasaje.contains("Amo como soy, amo mi nariz aguileña"), pasaje);
        assertFalse(pasaje.contains(".indd"), pasaje);
        assertFalse(pasaje.contains("6/24"), pasaje);
        assertFalse(pasaje.contains("grado de secundaria"), pasaje);
        assertFalse(pasaje.contains("Explícalo"), pasaje);
        assertFalse(pasaje.contains("6. En el texto"), pasaje);
        // La pregunta del entrevistador es parte de la lectura y se conserva.
        assertTrue(pasaje.contains("¿Cuáles son tus mayores obstáculos?"), pasaje);
    }

    @Test
    @DisplayName("C28: se quita el recuadro 'Recuerda' pegado a mitad de la lectura y el rótulo [Fuente]")
    void sinRecuadroNiRotulo() {
        String texto = "Las manchas son una corteza que se forma porque ese astro nos va dando su Recuerda Durante la "
                + "lectura puedes subrayar o marcar aquello que llame más tu atención. También puedes hacerte la "
                + "siguiente pregunta: ¿qué es lo más importante que me dice este párrafo? luz. [Fuente: ficha.pdf]";

        String limpio = TextoBaseGuard.sinRuidoDePdf(texto);

        assertFalse(limpio.contains("subrayar"), limpio);
        assertFalse(limpio.contains("[Fuente"), limpio);
        assertTrue(limpio.contains("nos va dando su") && limpio.contains("luz."), limpio);
    }

    private static Map<String, Object> conEnunciado(String enunciado) {
        Map<String, Object> r = new LinkedHashMap<>();
        r.put("enunciado", enunciado);
        return r;
    }

    @Test
    @DisplayName("C9: se descartan las que remiten a una tabla o a una experiencia de la ficha sin mostrarla")
    void descartaReferenciasSinTextoBase() {
        Map<String, Object> tabla = conEnunciado("Según los datos de la tabla, ¿qué relación hay entre el tiempo y la temperatura?");
        Map<String, Object> varillas = conEnunciado("Un estudiante desea verificar si un material nuevo actúa como aislante térmico basándose en la experiencia de las varillas. ¿Qué procedimiento debería seguir?");
        Map<String, Object> grafico = conEnunciado("¿Qué muestra el gráfico sobre la temperatura?");
        Map<String, Object> unaTabla = conEnunciado("Al organizar tus datos en una tabla de tiempo versus temperatura, ¿qué procedimiento es el correcto?");
        Map<String, Object> concepto = conEnunciado("¿Qué ocurre cuando los gases de efecto invernadero se acumulan en exceso?");
        Map<String, Object> conTexto = conEnunciado("Según los datos de la tabla, ¿qué ocurre con la temperatura?");
        conTexto.put("texto_base", "Sebastián registra los datos de su experiencia en la siguiente tabla.");
        List<Object> lote = new ArrayList<>(List.of(tabla, varillas, grafico, unaTabla, concepto, conTexto));

        assertEquals(List.of("la experiencia de las varillas"), TextoBaseGuard.referenciasSinTextoBase(varillas));
        assertEquals(List.of("el glosario"), TextoBaseGuard.referenciasSinTextoBase(
                conEnunciado("¿Qué diferencia existe entre una herramienta y un instrumento según el glosario?")));
        assertEquals(List.of("según la ficha"), TextoBaseGuard.referenciasSinTextoBase(
                conEnunciado("¿Qué conclusión obtuvo el estudiante según la ficha?")));
        assertTrue(TextoBaseGuard.referenciasSinTextoBase(conEnunciado("¿Qué texto escribirías para explicar tu hipótesis?")).isEmpty());
        assertEquals(3, TextoBaseGuard.descartarReferenciasSueltas(lote));
        assertEquals(List.of(unaTabla, concepto, conTexto), lote);
    }

    @Test
    @DisplayName("C11: una pregunta sobre 'la experiencia' sin nombrar a nadie recibe el pasaje del caso principal")
    void completaElCasoSinNombre() {
        Map<String, Object> experiencia = conEnunciado("¿Qué función cumplen las variables intervinientes en la experiencia planteada?");
        Map<String, Object> conTabla = conEnunciado("Según la tabla del experimento, ¿qué varilla conduce mejor?");
        Map<String, Object> concepto = conEnunciado("¿Por qué los metales conducen bien el calor?");
        List<Object> lote = new ArrayList<>(List.of(experiencia, conTabla, concepto));

        assertEquals(1, TextoBaseGuard.completarCasos(lote, FICHA_2));
        assertTrue(experiencia.get("texto_base").toString().startsWith("Alexander es un estudiante"));
        assertFalse(conTabla.containsKey("texto_base"));
        assertFalse(concepto.containsKey("texto_base"));
    }

    @Test
    @DisplayName("C12: se elige el caso cuya presentación explica la pregunta, no la persona más nombrada")
    void eligeElCasoMasCercano() {
        String material = TextoBaseGuard.ROTULO_FUENTE + " ficha.pdf]\n"
                + "En su escuela, Nicolás ha investigado que el calentamiento global es un fenómeno natural. Luego Nicolás observa "
                + "fotos del nevado y Nicolás nota que el hielo retrocede año tras año en muchos lugares del planeta.\n"
                + "Alexander es un estudiante de segundo año. Él busca vinagre, bicarbonato de sodio, dos botellas de plástico y un "
                + "termómetro. Luego, coloca el termómetro dentro de la botella 1 y Alexander registra la temperatura.";
        java.util.Set<String> nombres = java.util.Set.of("Nicolás", "Alexander");
        String literal = TextoBaseGuard.soloLiteral(material);

        assertEquals("Nicolás", TextoBaseGuard.nombrePrincipal(nombres, literal));
        assertEquals("Alexander", TextoBaseGuard.casoMasCercano(
                "¿Qué función cumple el bicarbonato de sodio al unirse con el vinagre en la botella 2 durante la experiencia?", nombres, literal));
    }

    @Test
    @DisplayName("C12: secuencia descrita sin texto, y tabla pedida con un texto base que no la trae")
    void descartaSecuenciaYTablaAusente() {
        Map<String, Object> secuencia = conEnunciado("¿Qué paso operativo debes ejecutar inmediatamente después según la secuencia descrita?");
        Map<String, Object> sinTabla = conEnunciado("¿Qué conclusión se obtiene al comparar la hipótesis de Alexander con los datos numéricos obtenidos en la tabla?");
        sinTabla.put("texto_base", "Alexander es un estudiante del segundo año. Él quiere comprobar la siguiente hipótesis sobre el dióxido de carbono.");
        Map<String, Object> conTabla = conEnunciado("¿Qué muestra la tabla sobre el vidrio?");
        conTabla.put("texto_base", "Sebastián registra los datos de su experiencia en la siguiente tabla: vidrio 183 s, aluminio 62,5 s.");
        List<Object> lote = new ArrayList<>(List.of(secuencia, sinTabla, conTabla));

        assertEquals(2, TextoBaseGuard.descartarReferenciasSueltas(lote));
        assertEquals(List.of(conTabla), lote);
    }

    @Test
    void detectaDefinicionesDelMaterial() {
        assertEquals(List.of("planteadas en el material"), TextoBaseGuard.referenciasSinTextoBase(conEnunciado(
                "¿Qué diferencia existe entre una herramienta y un instrumento según las definiciones planteadas en el material?")));
        assertTrue(TextoBaseGuard.referenciasSinTextoBase(conEnunciado(
                "¿Cómo cambia la conducción según la temperatura del material?")).isEmpty());
    }

    @Test
    @DisplayName("C17: remisiones a algo indicado o a seguir, también en las alternativas y con texto base que no lo trae")
    void descartaRemisionesExplicitas() {
        Map<String, Object> formula = conEnunciado("Para obtener el dióxido de carbono en tu propio experimento siguiendo la fórmula, ¿qué sustancias debes juntar?");
        Map<String, Object> enAlternativa = conEnunciado("¿Cómo debes colocar la botella principal?");
        enAlternativa.put("opciones_o_respuesta", List.of("A) En un lugar donde la luz caiga de manera indirecta tal como se indica en el procedimiento",
                "B) Expuesta directamente bajo los rayos del sol"));
        Map<String, Object> definiciones = conEnunciado("¿Qué significado físico tiene la temperatura según las definiciones planteadas en el estudio de este fenómeno?");
        definiciones.put("texto_base", "Alexander es un estudiante del segundo año. Él quiere comprobar la siguiente hipótesis sobre el dióxido de carbono.");
        Map<String, Object> conProcedimiento = conEnunciado("Tal como se indica en el procedimiento, ¿dónde se coloca el termómetro?");
        conProcedimiento.put("texto_base", "El procedimiento es el siguiente: coloca el termómetro dentro de la botella 1 y asegúralo con plastilina.");
        Map<String, Object> concepto = conEnunciado("¿Qué procedimiento seguirías para comparar dos materiales?");

        assertTrue(TextoBaseGuard.remiteSinMostrar(formula));
        assertTrue(TextoBaseGuard.remiteSinMostrar(enAlternativa));
        assertTrue(TextoBaseGuard.remiteSinMostrar(definiciones));
        assertFalse(TextoBaseGuard.remiteSinMostrar(conProcedimiento));
        assertFalse(TextoBaseGuard.remiteSinMostrar(concepto));
    }

    @Test
    @DisplayName("C17: el texto base pierde las consignas de la ficha y la pregunta inicial, y conserva el caso")
    void quitaConsignasDeLaFicha() {
        String conConsignas = "¿De qué manera Sebastián analiza los datos obtenidos? 1.° Él observa los resultados de la tabla. "
                + "Escribe, de manera concreta, los resultados que obtuvo en su indagación: "
                + "Explica qué significan los resultados tomando como base el resumen: "
                + "Resultados: • La canica de la varilla de madera no cayó.";
        assertEquals("1.° Él observa los resultados de la tabla. Resultados: • La canica de la varilla de madera no cayó.",
                TextoBaseGuard.limpiarConsignas(conConsignas));
        assertEquals("Sebastián registra los datos en la siguiente tabla: • Es importante repetir la experiencia.",
                TextoBaseGuard.limpiarConsignas("Sebastián registra los datos en la siguiente tabla: 3 Registro mis observaciones. • Es importante repetir la experiencia."));
        // "Explica" sin dos puntos puede ser parte del caso; las filas de una tabla conservan sus saltos de línea.
        assertEquals("Explica que el metal conduce mejor.", TextoBaseGuard.limpiarConsignas("Explica que el metal conduce mejor."));
        assertEquals("Material | Tiempo\nvidrio | 183 s", TextoBaseGuard.limpiarConsignas("Material | Tiempo\nvidrio | 183 s"));
    }

    @Test
    @DisplayName("C20: se quita la oración final que anuncia algo con dos puntos y no lo trae")
    void quitaElAnuncioSinContinuacion() {
        assertEquals("Nicolás quiere medir la temperatura del agua.",
                TextoBaseGuard.limpiarConsignas("Nicolás quiere medir la temperatura del agua. Él busca los siguientes materiales:"));
        assertEquals("Agua a 2.5 litros por minuto.",
                TextoBaseGuard.limpiarConsignas("Agua a 2.5 litros por minuto. Usa 1.5 g de:"));
        assertEquals("Material | Tiempo\nvidrio | 183 s",
                TextoBaseGuard.limpiarConsignas("Material | Tiempo\nvidrio | 183 s\nObserva:"));
        // Con la lista después de los dos puntos, se queda.
        assertEquals("Él busca los siguientes materiales: un vaso y un termómetro.",
                TextoBaseGuard.limpiarConsignas("Él busca los siguientes materiales: un vaso y un termómetro."));
    }

    @Test
    @DisplayName("C29: se completa la oración cortada entre dos trozos y se quita la cola repetida")
    void reparaLasCosturasEntreTrozos() {
        // Dos trozos del material que se solapan, como los entrega la búsqueda.
        String material = "Por esto, los planetas están obligados a girar en torno del Sol. Es muy posible que entonces"
                + " la Tierra fuese un sol poblado por animales.\n\n---\n\ny posible que entonces la Tierra fuese un sol"
                + " poblado por animales. Las partículas habrán hecho girar hasta los orbes más pequeños de su esfera.";
        assertEquals("Por esto, los planetas están obligados a girar en torno del Sol. Es muy posible que entonces la Tierra fuese un sol.",
                TextoBaseGuard.repararCosturas("Por esto, los planetas están obligados a girar en torno del Sol. y posible que entonces la Tierra fuese un sol.", material));
        // Empieza a mitad de palabra: se completa desde el comienzo de la oración.
        assertEquals("Es muy posible que entonces la Tierra fuese un sol poblado.",
                TextoBaseGuard.repararCosturas("y posible que entonces la Tierra fuese un sol poblado.", material));
        // La cola sin cerrar que repite lo ya dicho se quita.
        assertEquals("Las partículas habrán hecho girar hasta los orbes más pequeños de su esfera.",
                TextoBaseGuard.repararCosturas("Las partículas habrán hecho girar hasta los orbes más pequeños de su esfera. irar hasta los orbes más peq", material));
        // Lo que no está en el material, o ya empieza así en él, queda igual.
        assertEquals("Se usa etc. y otros recursos.", TextoBaseGuard.repararCosturas("Se usa etc. y otros recursos.", "Se usa etc. y otros recursos."));
        assertEquals("Un verso sin punto final", TextoBaseGuard.repararCosturas("Un verso sin punto final", material));
    }

    @Test
    @DisplayName("C29: dos textos base que son en su mayor parte el mismo párrafo cuentan como el mismo pasaje")
    void reconoceElMismoPasaje() {
        String parrafo = "Partículas que estarían formadas de cierta manera parecida se unieron y con ello se creó el aire."
                + " Otras que por su figura serían capaces de tener un movimiento circular compondrían los globos que se llaman astros.";
        assertTrue(TextoBaseGuard.mismoPasaje(parrafo, "También vi más tarde que todos los mundos tienen otros pequeños mundos. " + parrafo));
        assertTrue(TextoBaseGuard.mismoPasaje("Otras que por su figura serían capaces de tener un movimiento circular", parrafo));
        assertFalse(TextoBaseGuard.mismoPasaje(parrafo, "Amo como soy, amo mi nariz aguileña, mi rostro redondo y mi metro sesenta."));
        assertFalse(TextoBaseGuard.mismoPasaje(parrafo, null));
    }

    @Test
    void laFidelidadCuentaSecuenciasDeTresPalabras() {
        assertEquals(1.0, TextoBaseGuard.fidelidad("reloj con cronómetro y agua muy caliente", FICHA), 1e-9);
        assertEquals(0.0, TextoBaseGuard.fidelidad("agua caliente reloj", FICHA), 1e-9);
    }
}
