# Runbook operativo de Carabo

## Completar Configuración de una empresa

Revisado el **31 de octubre de 2026**. Este procedimiento describe el comportamiento actual; no cambia ambientes, series, credenciales ni documentos existentes.

1. **Elegir empresa y ambiente.** En Carabo → Configuración → Configurar empresa, comprobar el negocio seleccionado. Mantener Acme de pruebas en **BETA**. Cambiar ese selector a Producción no crea una instalación separada ni convierte datos ficticios en datos fiscales reales.
2. **Identidad del emisor.** Razón social es el nombre del negocio en Carabo; RUC del emisor y nombre fiscal deben identificar al emisor tributario. Nombre comercial es opcional. Para uso real, dirección fiscal y ubigeo deben corresponder al emisor. La dirección de salida de la GRE proviene del almacén y puede ser distinta: la dirección ficticia de Piérola configurada en Birdport no cambia automáticamente el domicilio fiscal de Carabo.
3. **Canal.** Seleccionar **SUNAT directo** para la integración directa disponible. OSE requiere proveedor contratado y un adaptador compatible; elegir esa opción por sí sola no habilita cualquier servicio comercial. Ver [selección OSE](../ose-provider-selection.md).
4. **Ingresar credenciales desde la UI.** **Credenciales de esta empresa** muestra tarjetas de Acceso SOL, SUNAT GRE, Certificado digital y Proveedor OSE. Cada dato indica **Guardado**, **Sin registrar** o **Revisar**; los valores guardados permanecen ocultos. Pulsar **Configurar** o **Actualizar** en una tarjeta abre sus campos. Si el dato ya existe, la etiqueta indica **Nuevo/Nueva…**: el campo sirve para reemplazarlo, no representa un dato perdido. Completar lo necesario y pulsar **Guardar cambios**. Se puede ingresar cualquier credencial por pantalla; el TXT es una alternativa para esos mismos datos. Los campos vacíos conservan los valores actuales. **Cancelar** descarta los valores ingresados sin enviarlos. No se necesitan archivos del servidor por cliente ni escribir referencias `secret://`. La API devuelve exclusivamente `configured`/`usable`, nunca valores, contraseñas ni referencias internas. **Guardado** indica que Carabo puede leer el valor, no que SUNAT lo haya autenticado. **Revisar** indica un dato registrado que no se puede resolver.
5. **Obtener credenciales GRE.** En SOL del emisor, abrir **Credenciales de API SUNAT → Gestión Credenciales de API SUNAT**, registrar la aplicación y obtener `client_id` y `client_secret`. Para Carabo GRE, marcar únicamente **GRE Emisión de Comprobantes `/v1/contribuyente/gem`** y seleccionar alcance **Desktop**, como en el manual oficial. Nombre sugerido: `Carabo DEV`; URL: `https://dev.tordo.io/carabo/ui/`. Copiar el ID y la clave completos en sus campos de la UI, conservando los signos `=` finales. Son credenciales distintas de la API key Tordo/SAP → Carabo. La autenticación GRE combina aplicación y usuario SOL. [Manual oficial SUNAT, pp. 3–5](https://cpe.sunat.gob.pe/sites/default/files/inline-files/Manual_Servicios_GRE%20%281%29_0.pdf).
6. **Alternativa: TXT.** Abrir **Importar TXT** y pulsar **Descargar plantilla vacía**, completar localmente las líneas necesarias y cargar el archivo en **Importar credenciales**. Se admite UTF-8 (con o sin BOM), CRLF/LF y comentarios que comiencen por `#`; máximo 16 KB. Se divide cada línea por el primer `=` para conservar claves Base64. Campos desconocidos, duplicados, caracteres de control y archivos sin cambios se rechazan sin aplicar la actualización. El TXT temporal del servidor se elimina al terminar. La plantilla siempre contiene únicamente:

   ```ini
   SOL_USER=
   SOL_PASSWORD=
   GRE_CLIENT_ID=
   GRE_CLIENT_SECRET=
   CERTIFICATE_PASSWORD=
   OSE_API_TOKEN=
   ```

   Descargar de nuevo **nunca exporta las claves guardadas**. El archivo descargado que se completa localmente contiene secretos: custodiarlo como las credenciales originales. El token OSE es opcional para SUNAT directo. La contraseña de un certificado ya cargado se verifica antes de aceptar su cambio; para un certificado nuevo, usar la acción **Subir certificado**, que permite ingresar su contraseña directamente.

7. **Series de la pantalla.** Para el flujo Tordo, mantener los respaldos actuales y administrar series, rangos y asignación en **Aquila → Empresas → empresa → Series**, por sucursal y caja. Operation envía la identidad fiscal completa. Las cuatro entradas de Carabo no llevan un segundo correlativo y no cambian los documentos ya emitidos. Si se integra SAP, el adaptador debe enviar la serie y el número fiscal asignados allí. Consultar [responsabilidad de numeración y límites GRE](../external-integration.md#series-y-correlativos-tordo-sap-y-otros-erp).
8. **Otros campos.** Webhook es opcional y debe ser una URL HTTPS del receptor que procesa resultados; no es la URL de SUNAT. Una integración Tordo existente debe conservar su callback configurado. El máximo diario es una cuota de Carabo, no un rango fiscal ni un correlativo.
9. **Guardar y comprobar.** Guardar configuración. En la empresa, abrir el diagnóstico fiscal y comprobar identidad, certificado, referencias y canal. El certificado PKCS#12 se carga en la acción de certificado, ingresando su contraseña; se valida y se guarda cifrada. Si ya está registrado y vigente, no hace falta reemplazarlo por agregar GRE. Comprobar también `GET /carabo/api/dispatch-guides/readiness` con una identidad autorizada de la empresa: el diagnóstico general de CPE no incluye toda la configuración GRE, y el de GRE comprueba canal disponible y presencia/resolución de OAuth, no un envío ni una autenticación real ante SUNAT.
10. **Validación final.** Comparar el JSON con `/documents/validate` o `/dispatch-guides/validate` antes de emitir. Estos endpoints no generan un comprobante ni asignan correlativo. La prueba real de emisión debe conservar solicitud, XML, respuesta y CDR. Una respuesta de configuración correcta o un ticket pendiente no equivalen a aceptación. El traslado se habilita únicamente con la aceptación fiscal exigida por el flujo.

### Estado observado en Acme DEV

- Empresa `B20123456789`, emisor de prueba `20123456789`, ambiente BETA y SUNAT directo.
- Usuario SOL, referencia de contraseña SOL y certificado registrados. Esta inspección confirmó presencia en la configuración; no expuso secretos ni volvió a autenticar esas credenciales.
- ID y referencia de clave GRE todavía sin configurar.
- Respaldos actuales: factura `F001`, boleta `B001`, crédito `FC01`, débito `FD01`. Para notas vinculadas a boletas, la integración debe enviar su serie B; no usar los respaldos F como si sirvieran para ambas familias.
- Domicilio fiscal de prueba registrado: Av. Principal 123, ubigeo 150101. No se modificó al asignar Piérola a los almacenes.

### GRE de pruebas y reintentos

SUNAT declara que no ha considerado un ambiente de pruebas para la nueva GRE y ofrece SFS para validar el XML ([preguntas frecuentes, 17 y 18](https://cpe.sunat.gob.pe/node/122), consultadas el 31/10/2026). El host `gre-beta.sunat.gob.pe` del cliente anterior no resuelve DNS en este entorno. El SOAP beta que aparece en documentos antiguos no es el canal REST GRE 2.0.

Carabo conserva las solicitudes BETA/HOMOLOGATION con `BLOCKED_CONFIGURATION`, explica el motivo y no intenta autenticarlas ni enviarlas por el canal productivo. Las solicitudes antiguas no productivas que todavía tenían reintento programado se bloquean en el siguiente ciclo del procesador, sin esperar el backoff y sin envío. Las facturas beta mantienen su canal independiente. Completar claves GRE no habilita un canal BETA inexistente.

La lista de guías muestra el **último resultado guardado**, cuándo cambió el estado, cuándo se consultó la lista, fallos consecutivos y próximo intento. Consultar una guía sin ticket devuelve su estado guardado; no genera un envío.

`POST /dispatch-guides/{id}/retry` programa el mismo documento y conserva número, XML y último resultado. Supervisor/Admin/Root puede solicitarlo; una credencial productora requiere `DOCUMENT_EMIT`. Con ticket solo se consulta su resultado. Un envío incierto, rechazo o documento definitivo no se reenvía; requiere conciliación o el procedimiento fiscal correspondiente. La solicitud se bloquea también si el canal o la fecha no permiten continuar.

Procesador de envíos: cada 15 s. Consulta de tickets: cada 30 s. Tras fallos temporales, backoff de 1, 2, 4, 8, 16, 32 y 60 min; tras 8 fallos consecutivos se detiene el ciclo. Una solicitud manual de recuperación con ticket puede iniciar un nuevo ciclo de consulta. Falta de credenciales se revisa cada 5 min; no equivale a un intento de envío. Los errores reintentables previos al envío conservan su clasificación; resultados inciertos quedan bloqueados.

## Almacén seguro de credenciales: instalación y recuperación

El operador de plataforma configura **una única clave maestra por instalación**, no un archivo por empresa. `carabo.credentials.key-reference` (variable `CARABO_CREDENTIALS_KEY_REFERENCE`) usa por defecto `secret://tenant-credentials-key`, dentro de `CARABO_SECRETS_PATH` (`/run/secrets/carabo` por defecto). Debe contener exactamente 32 bytes codificados en Base64 o 64 dígitos hexadecimales, generados criptográficamente y legibles solo por el proceso/operador autorizado. Mantener el montaje de solo lectura. En DEV, el host monta `/opt/tordo-platform/.runtime/secrets/carabo` en `/run/secrets/carabo`.

Las contraseñas y tokens nuevos se cifran con AES-256-GCM, nonce aleatorio y autenticación ligada a empresa y campo. La tabla `carabo.tenant_credential` conserva versiones inmutables; la referencia activa y su versión se actualizan en la misma transacción, con bloqueo de la empresa. Las credenciales anteriores basadas en archivos siguen funcionando. Los administradores de empresa solo consultan/configuran su empresa activa; root mantiene el alcance de plataforma y las integraciones productoras no acceden a estas rutas.

Sin clave maestra válida la UI deshabilita el guardado y la API rechaza las escrituras secretas. No generar otra clave sobre una existente: invalidaría todas las credenciales cifradas. Respaldar la clave mediante el gestor de secretos **separadamente** del respaldo de BD, pero conservar ambos en un mismo punto de recuperación. Restaurar BD, volumen de certificados y clave original antes de reanudar emisión. La rotación de la clave maestra requiere un procedimiento de recifrado; cambiar el archivo no hace ese trabajo automáticamente.

Los certificados también se guardan con nombres versionados para que una transacción fallida no sobrescriba el certificado activo. Un fallo posterior a la escritura del archivo puede dejar una versión sin referencia: limpiar únicamente archivos que no estén referenciados en BD y una vez cerradas las transacciones, conservando las versiones necesarias para recuperación.

## Recuperar una emisión manual

En **Emisión Manual**, ingresa la serie y el correlativo que asignó la autoridad de numeración de la empresa. Al confirmar, Carabo conserva los datos y la clave de la solicitud en la pestaña, asociados al usuario y a la empresa activa.

Si se pierde la respuesta o se recarga la pestaña, abre **Solicitud guardada** y usa **Consultar estado**. Si Carabo aún no encuentra el comprobante, **Reenviar solicitud** utiliza el mismo contenido y la misma clave. Una respuesta de validación permite corregir el formulario. Un documento registrado se muestra con su estado fiscal real.

Si se cerró la pestaña, busca el comprobante por empresa, serie y número en **Documentos** antes de preparar otra solicitud. La prueba de Chromium simuló una respuesta perdida, recarga, cambio de empresa, consulta y reenvío. La aceptación con emisor y perfil fiscales queda registrada por ambiente.

## Custodia de comprobantes emitidos fuera de Carabo

`POST /external-documents` recibe facturas, boletas y notas UBL ya emitidas para el RUC y ambiente activos. Registra la identidad fiscal, el origen, el identificador externo, el actor, los hashes y los archivos originales. La custodia queda fuera del circuito de emisión, inventario y contabilidad.

- Un administrador de Carabo o Root puede cargar con su sesión y el encabezado `business-code`. El cuerpo identifica el origen con `sourceCode`. Un productor usa `X-Api-Key` y el permiso **Custodiar comprobantes ya emitidos** (`DOCUMENT_IMPORT`). Su origen proviene de la credencial. La consulta requiere Supervisor/Admin/Root en la empresa o `DOCUMENT_READ` en el productor que creó el expediente.
- Enviar `kind` con valor `ALREADY_ISSUED`, `environment` con el ambiente de origen, `externalId` con la referencia estable y `xml` con `base64` y `sha256`. El campo `cdr` es opcional y tiene la misma forma. El hash hexadecimal en minúsculas se calcula sobre los bytes originales, antes de convertir a Base64. Cada archivo admite hasta 1 MiB. El CDR admite XML o ZIP con un solo XML.
- La primera carga devuelve HTTP 201. Un reenvío idéntico recupera el mismo expediente con HTTP 200. Para incorporar el CDR pendiente, reenviar el mismo XML y referencia junto al CDR. Una evidencia distinta para una identidad o referencia ya archivada devuelve HTTP 409. Si se pierde el acuse, conservar y repetir el archivo original.
- `GET /external-documents/{id}` recupera el expediente. Las rutas `/{id}/xml` y `/{id}/cdr` descargan los bytes originales. `PENDING_CDR` identifica un CDR faltante. `CDR_PROVIDED` incluye el código reportado por el original. `STRUCTURAL_ONLY` identifica la comprobación de estructura, identidad y hashes. La autenticidad fiscal se concilia con la autoridad del emisor. [Manual del programador SUNAT](https://cpe.sunat.gob.pe/sites/default/files/inline-files/manual_programador%20%281%29.pdf#page=44).
- Conservar la clave maestra de Carabo con el respaldo de la base. Se cifra cada artefacto con AES-GCM vinculado a empresa, expediente y tipo. Antes del corte, validar Flyway V17 y V18 en una restauración del ambiente de destino. V17 conserva la migración de precisión instalada en Birdport. V18 agrega el archivo externo.

## Prevalidar un lote de solicitudes por emitir

`POST /documents/validate-batch` recibe un JSON de hasta 1 MiB con 1–100 solicitudes. Enviar `Content-Type: application/json` y `X-File-SHA256` con el SHA-256 de los bytes exactos. El productor utiliza `DOCUMENT_INGEST`. La respuesta incluye el reporte por fila, duplicados internos de referencia o correlativo y el hash calculado. Cada solicitud incluye serie, número, moneda, fecha y referencia estable. `cutoffAt` identifica el corte declarado por el productor.

El [esquema CARABO_DOCUMENTOS_V1](../../examples/carabo-documentos-v1.schema.json) permite comprobar la forma del archivo antes de enviarlo. La API comprueba también la fecha fiscal, la compatibilidad de la serie, la correspondencia de referencias, los números repetidos y la precisión de los importes.

```json
{
  "format": "CARABO_DOCUMENTOS_V1",
  "intent": "TO_ISSUE",
  "environment": "BETA",
  "cutoffAt": "2026-12-15T00:00:00Z",
  "documents": [
    {
      "externalId": "erp-42",
      "docType": "01",
      "series": "F001",
      "number": 42,
      "issueDate": "2026-12-14",
      "currency": "PEN",
      "receiver": {"docType": "6", "doc": "20131312955", "name": "Cliente de prueba"},
      "lines": [
        {"productCode": "P1", "productName": "Servicio", "unitCode": "NIU", "quantity": 1, "unitPrice": 100, "affectationCode": "10"}
      ]
    }
  ]
}
```

Ante errores, corregir el archivo, calcular de nuevo su hash y repetir la validación. Usa el RUC y el canal configurados para la empresa. El contrato del lote rechaza ambos campos en las filas y conserva los valores decimales con la precisión de persistencia. Los comprobantes ya emitidos se incorporan por `/external-documents`.

### Confirmar y conciliar el lote

1. Enviar los mismos bytes mediante `POST /documents/ingestion-batches`, con `Content-Type: application/json`, `X-File-SHA256` y `X-Confirm-Intent: TO_ISSUE`. Se requiere el permiso de productor `DOCUMENT_INGEST` o una sesión de Supervisor, Admin o Root en la empresa. Si alguna fila falla o su identidad fiscal ya existe, se rechaza la confirmación completa. HTTP 202 devuelve el ID duradero y la ubicación del lote.
2. Si se pierde el acuse, repetir la misma solicitud. HTTP 200 recupera el lote y los IDs originales. Para consultar el avance usa `GET /documents/ingestion-batches/{id}`. Una API key requiere `DOCUMENT_READ` y sólo consulta los lotes de su productor.
3. Descargar `GET /documents/ingestion-batches/{id}/export` para conciliar referencias, fechas, estados y montos. Los importes se devuelven como cadenas decimales, con totales por moneda, tipo y estado. Cada fila enlaza el XML y el CDR, que se descargan cuando están disponibles. El recibo representa el estado actual al consultarlo. El ERP registra por separado su acuse de importación.
4. Si el proceso queda bloqueado antes del envío, reparar la configuración del mismo emisor y ambiente y volver a programar el comprobante desde su acción **Reintentar**. Si el envío quedó reclamado sin respuesta, recuperar el resultado por identidad ante el proveedor fiscal antes de cualquier otro envío. Un ticket permite consultar su resultado. [Manual de SUNAT sobre consulta de CDR y de tickets](https://cpe.sunat.gob.pe/sites/default/files/inline-files/manual_programador%20%281%29.pdf#page=24).

El lote comienza con filas `QUEUED`. El estado fiscal de cada fila se actualiza al recibir el resultado. Flyway V19 agrega los lotes y dos columnas opcionales al documento. Antes del corte, verificar V17–V19 sobre una restauración del ambiente de destino y conservar los lotes confirmados y el volumen documental en el mismo punto de recuperación. Si se revierte la versión de la API, primero conciliar las filas en curso con la versión que conoce el protocolo de lotes.

En factura y boleta, el descuento por ítem queda registrado en su línea. Por ejemplo, dos unidades de 100 con 10 de descuento dejan una base de 190,00, IGV de 34,20 e importe a pagar de 224,20 en el caso gravado del laboratorio. [Guía UBL 2.1 de SUNAT sobre descuentos por ítem](https://cpe.sunat.gob.pe/sites/default/files/inline-files/guia%2Bxml%2Bfactura%2Bversion%202-1%2B1%2B0%20%282%29_0%20%282%29.pdf#page=61).

## API caída

1. Confirmar `/carabo/api/health` y revisar `docker logs tordo_dev-carabo-1` usando el correlation ID.
2. Verificar PostgreSQL, RabbitMQ, secretos y volumen documental antes de reiniciar solo `carabo`.
3. No eliminar colas, DLQ, archivos ni filas. Escalar si Flyway no queda en la versión esperada.

## Mensajes DEAD/DLQ

1. Abrir **Carabo → Entregas y webhooks** y revisar error, tenant e idempotency key.
2. Corregir configuración o payload. Un supervisor puede usar **Replay** una sola vez por intento.
3. Confirmar `REPLAYED`, luego un nuevo registro `PROCESSED`; si vuelve a `DEAD`, detener replay y escalar.

## Webhook agotado

1. Validar URL, DNS, TLS y que el receptor acepte `X-Carabo-Event-Id`, timestamp y firma HMAC v1.
2. Corregir el receptor y usar **Reactivar entrega**. Nunca deshabilitar la protección SSRF para destinos públicos.

## SUNAT u OSE no disponible

1. Separar rechazo fiscal permanente de timeout/HTTP 429/5xx reintentable.
2. Revisar certificado, credenciales y preflight del tenant sin imprimir secretos.
3. El scheduler aplicará backoff; no emitir nuevamente con otra idempotency key.
4. Para OSE, `CIRCUIT_OPEN` se recupera automáticamente después de 60 segundos.

## Certificado próximo a vencer

1. Cargar el PKCS#12 nuevo y su contraseña desde la UI; Carabo valida identidad de firma y vigencia antes de activarlo.
2. Ejecutar preflight y una emisión beta antes de retirar el certificado anterior.

## Restore documental

1. Detener solamente productores/worker de Carabo durante la ventana.
2. Restaurar BD y volumen desde el mismo manifiesto, comprobar checksum e inventario por tenant.
3. Reanudar y conciliar documentos, outbox, RC/RA y mensajes asíncronos antes de abrir emisión.

## Activación de captura y confianza del firmante

Las migraciones 021 y 022 del repositorio se empaquetan como Flyway V20 y V21. Probar sobre copia y revisar el historial de Flyway antes de actualizar la API. El alta de un tenant por sí sola deja desactivada la captura manual. Antes del cambio, inventariar los negocios que hoy emiten desde la interfaz y asignarles el modo adquirido. La siguiente consulta parametrizada corresponde al aprovisionador autorizado. La revisión debe incrementarse en uno y la referencia debe identificar la decisión de adquisición o cambio.

```sql
INSERT INTO carabo.capture_profile (business_code,revision,mode,reference,actor)
VALUES (:business_code,:next_revision,:mode,:change_reference,:actor);
```

- `STANDALONE` habilita la captura para el usuario con cuenta, membresía, licencia, rol y permiso vigentes. `INTEGRATED` y `SUITE` mantienen la emisión mediante productor. El cambio se registra por nueva revisión y conserva los acuses. Para revertir, registrar otra revisión autorizada.
- Verificar en `/access/businesses` el valor de `manualCapture`. Probar también URL directa y comando con el rol revocado. La cola de integración requiere un productor. El historial de una empresa queda dentro de esa empresa.
- Montar el paquete PEM de CA aprobadas por el operador en una ruta de solo lectura separada del volumen de archivos subidos. Definir `CARABO_CERTS_TRUST_ANCHORS` con la ruta interna. Incluir la cadena de intermedias en el PKCS#12. La API comprueba la cadena al cargar con CA configuradas y al firmar documentos, lotes y guías. La comprobación de disponibilidad de producción marca el bloqueo si falta confianza. BETA sin CA permite la identidad efímera del laboratorio.
- El control [PKIX de Java](https://docs.oracle.com/en/java/javase/21/docs/api/java.base/java/security/cert/PKIXParameters.html) trabaja sin red. La vigencia, uso de clave, coincidencia RSA y ruta hasta una CA se comprueban por separado de la revocación. Para producción queda a cargo del operador comprobar revocación y titularidad y validar el canal real. No cargar una CA tomada del mismo PFX del usuario como ancla.
- V21 conserva `0101` en comprobantes existentes. En BETA se probaron dos casos de la [guía de factura electrónica de SUNAT](https://cpe.sunat.gob.pe/sites/default/files/inline-files/guia%2Bxml%2Bfactura%2Bversion%202-1%2B1%2B0%20%282%29_0%20%282%29.pdf), factura al contado en PEN con `operationType=0104` y afectación 10 por el anticipo recibido, y transferencia íntegramente gratuita con `affectationCode=35`, `unitPrice=0` y `referenceUnitPrice` positivo. Corresponden a la emisión inicial del anticipo y al ejemplo de transferencia de las páginas finales. La imputación de anticipos a una factura posterior, las mezclas con líneas onerosas y otros supuestos de gratuidad están fuera de este perfil. No habilitar estos supuestos en producción sin contrato y validación de la autoridad.
- Para descuentos por ítem en 01 y 03 se exige importe monetario de hasta dos decimales y saldo positivo. Las notas 07 y 08 con descuento de línea, y una venta con precio neto cero sin tratamiento explícito de gratuidad, se rechazan.
