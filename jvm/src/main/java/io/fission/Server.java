package io.fission;

import java.io.File;
import java.io.IOException;
import java.net.URL;
import java.net.URLClassLoader;
import java.util.logging.Level;
import java.util.logging.Logger;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.EnableAutoConfiguration;
import org.springframework.http.RequestEntity;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestMethod;
import org.springframework.web.bind.annotation.RestController;

@RestController
@EnableAutoConfiguration
public class Server {

	private volatile Function fn;

	private static final Logger logger = Logger.getGlobal();

	@RequestMapping(value = {"/", "/**"}, method = { RequestMethod.GET, RequestMethod.POST, RequestMethod.DELETE,
			RequestMethod.PUT })
	ResponseEntity<Object> home(RequestEntity<?> req) {
		if (fn == null) {
			return ResponseEntity.badRequest().body("Container not specialized");
		} else {
			return ((ResponseEntity<Object>) ((Function) fn).call(req, null));
		}
	}

	@PostMapping(path = "/v2/specialize", consumes = "application/json")
	ResponseEntity<String> specialize(@RequestBody FunctionLoadRequest req) {
		long startTime = System.nanoTime();
		if (req == null || req.getFilepath() == null || !new File(req.getFilepath()).isFile()) {
			return ResponseEntity.badRequest().body("Function JAR not found");
		}
		String entryPoint = req.getFunctionName();
		if (entryPoint == null || entryPoint.isBlank()) {
			return ResponseEntity.badRequest().body("Entrypoint class is missing in the function");
		}

		// Resolve only the entry point. The JVM selects the correct class
		// version in multi-release JARs and loads dependencies on demand.
		URLClassLoader loader = null;
		try {
			URL jar = new File(req.getFilepath()).toURI().toURL();
			loader = URLClassLoader.newInstance(new URL[] { jar }, getClass().getClassLoader());
			fn = loader.loadClass(entryPoint).asSubclass(Function.class).getDeclaredConstructor().newInstance();
			// Keep the successful loader available for lazy class and resource loads.
			loader = null;
		} catch (ReflectiveOperationException | ClassCastException | LinkageError | IOException e) {
			logger.log(Level.WARNING, "Could not load function entry point", e);
			return ResponseEntity.badRequest().body("Error loading function entry point or dependent class");
		} finally {
			if (loader != null) {
				try {
					loader.close();
				} catch (IOException e) {
					logger.log(Level.WARNING, "Could not close failed function loader", e);
				}
			}
		}
		long elapsedTime = System.nanoTime() - startTime;
		logger.log(Level.INFO, "Specialize call done in: {0} ms", elapsedTime / 1000000);
		return ResponseEntity.ok("Done");
	}

	public static void main(String[] args) throws Exception {
		SpringApplication.run(Server.class, args);
	}

}