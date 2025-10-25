package io.learnk8s.knote;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.data.annotation.Id;
import org.springframework.data.mongodb.core.mapping.Document;
import org.springframework.data.mongodb.repository.MongoRepository;
import org.springframework.stereotype.Controller;
import org.springframework.ui.Model;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.ResponseBody;
import org.springframework.web.multipart.MultipartFile;
import org.springframework.http.MediaType;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.context.properties.EnableConfigurationProperties;

import lombok.Setter;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.AllArgsConstructor;

import org.commonmark.node.Node;
import org.commonmark.parser.Parser;
import org.commonmark.renderer.html.HtmlRenderer;

import io.minio.MinioClient;
import io.minio.BucketExistsArgs;
import io.minio.MakeBucketArgs;
import io.minio.PutObjectArgs;
import io.minio.GetObjectArgs;

import org.apache.commons.io.IOUtils;

import jakarta.annotation.PostConstruct;
import java.io.IOException;
import java.io.InputStream;
import java.util.List;
import java.util.Collections;
import java.util.UUID;

@SpringBootApplication
public class KnoteApplication {
    public static void main(String[] args) {
        SpringApplication.run(KnoteApplication.class, args);
    }
}

@Document(collection = "notes")
@Setter
@Getter
@NoArgsConstructor
@AllArgsConstructor
class Note {
    @Id
    private String id;
    private String description;
}

interface NotesRepository extends MongoRepository<Note, String> {
}

@ConfigurationProperties(prefix = "knote")
@Getter
@Setter
class KnoteProperties {
    private String minioHost = "localhost:9000";
    private String minioBucket = "knote";
    private String minioAccessKey = "admin";
    private String minioSecretKey = "password123";
    private boolean minioReconnectEnabled = true;
}

@Controller
@EnableConfigurationProperties(KnoteProperties.class)
class KNoteController {

    @Autowired
    private NotesRepository notesRepository;

    @Autowired
    private KnoteProperties properties;

    private MinioClient minioClient;
    private boolean minioInitialized = false;
    private final Parser parser = Parser.builder().build();
    private final HtmlRenderer renderer = HtmlRenderer.builder().build();

    @PostConstruct
    public void init() {
        System.out.println("Iniciando KNote con MinIO...");
        testMongoDBConnection();
        initMinio();
    }

    private void testMongoDBConnection() {
        try {
            long count = notesRepository.count();
            System.out.println("MongoDB conectado. Notas en DB: " + count);
        } catch (Exception e) {
            System.err.println(" Error con MongoDB: " + e.getMessage());
        }
    }

    private void initMinio() {
        try {
            System.out.println(" Conectando a MinIO: http://" + properties.getMinioHost());

            minioClient = MinioClient.builder()
                    .endpoint("http://" + properties.getMinioHost())
                    .credentials(properties.getMinioAccessKey(), properties.getMinioSecretKey())
                    .build();

            minioClient.listBuckets();
            System.out.println("Conexión a MinIO exitosa");

            boolean bucketExists = minioClient.bucketExists(
                    BucketExistsArgs.builder().bucket(properties.getMinioBucket()).build());

            if (!bucketExists) {
                minioClient.makeBucket(
                        MakeBucketArgs.builder().bucket(properties.getMinioBucket()).build());
                System.out.println(" Bucket creado: " + properties.getMinioBucket());
            } else {
                System.out.println(" Bucket existente: " + properties.getMinioBucket());
            }

            minioInitialized = true;
            System.out.println("🎉 MinIO inicializado correctamente!");

        } catch (Exception e) {
            System.err.println(" Error inicializando MinIO: " + e.getMessage());
        }
    }

    @GetMapping("/")
    public String index(Model model) {
        getAllNotes(model);
        model.addAttribute("minioStatus", minioInitialized ?
                "MinIO conectado - Puedes subir imágenes" :
                " MinIO no disponible");
        return "index";
    }

    private void getAllNotes(Model model) {
        try {
            List<Note> notes = notesRepository.findAll();
            Collections.reverse(notes);
            model.addAttribute("notes", notes);
        } catch (Exception e) {
            model.addAttribute("notes", Collections.emptyList());
        }
    }

    @PostMapping("/note")
    public String saveNotes(@RequestParam("image") MultipartFile file,
                            @RequestParam String description,
                            @RequestParam(required = false) String publish,
                            @RequestParam(required = false) String upload,
                            Model model) throws IOException {

        if (publish != null && publish.equals("Publish")) {
            saveNote(description);
            return "redirect:/";
        }

        if (upload != null && upload.equals("Upload")) {
            if (file != null && !file.isEmpty() && file.getOriginalFilename() != null) {
                if (!minioInitialized) {
                    model.addAttribute("error", "MinIO no disponible");
                } else {
                    try {
                        uploadImage(file, description, model);
                        model.addAttribute("success", " Imagen subida correctamente!");
                    } catch (Exception e) {
                        model.addAttribute("error", "Error: " + e.getMessage());
                    }
                }
            } else {
                model.addAttribute("error", "Selecciona un archivo");
            }
            getAllNotes(model);
            return "index";
        }

        getAllNotes(model);
        return "index";
    }

    private void saveNote(String description) {
        if (description != null && !description.trim().isEmpty()) {
            try {
                Node document = parser.parse(description.trim());
                String htmlDescription = renderer.render(document);
                Note note = new Note();
                note.setDescription(htmlDescription);
                notesRepository.save(note);
                System.out.println(" Nota guardada con Markdown");
            } catch (Exception e) {
                Note note = new Note();
                note.setDescription(description);
                notesRepository.save(note);
                System.out.println(" Nota guardada (texto plano)");
            }
        }
    }

    private void uploadImage(MultipartFile file, String description, Model model) throws Exception {
        String originalFilename = file.getOriginalFilename();
        String fileExtension = originalFilename.substring(originalFilename.lastIndexOf(".") + 1);
        String fileId = UUID.randomUUID().toString() + "." + fileExtension;

        System.out.println("Subiendo imagen: " + originalFilename);

        minioClient.putObject(
                PutObjectArgs.builder()
                        .bucket(properties.getMinioBucket())
                        .object(fileId)
                        .stream(file.getInputStream(), file.getSize(), -1)
                        .contentType(file.getContentType())
                        .build()
        );

        String updatedDescription = description + " ![](/img/" + fileId + ")";
        model.addAttribute("description", updatedDescription);
        System.out.println("Imagen subida: " + fileId);
    }

    @GetMapping(value = "/img/{name}", produces = MediaType.IMAGE_JPEG_VALUE)
    public @ResponseBody byte[] getImageByName(@PathVariable String name) throws Exception {
        try (InputStream imageStream = minioClient.getObject(
                GetObjectArgs.builder()
                        .bucket(properties.getMinioBucket())
                        .object(name)
                        .build())) {
            return IOUtils.toByteArray(imageStream);
        }
    }
}