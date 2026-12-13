package io.fission;

import java.io.File;
import java.io.IOException;
import java.net.URL;
import java.net.URLClassLoader;
import java.util.logging.Level;
import java.util.logging.Logger;

import javax.ws.rs.DELETE;
import javax.ws.rs.GET;
import javax.ws.rs.POST;
import javax.ws.rs.PUT;
import javax.ws.rs.Path;
import javax.ws.rs.container.ContainerRequestContext;
import javax.ws.rs.core.Context;
import javax.ws.rs.core.Response;

@Path("/")
public class JerseyServer {

	private static volatile Function<ContainerRequestContext, Response> fn;

	private static final Logger logger = Logger.getGlobal();

	@GET
	public Response home(@Context ContainerRequestContext request) {
		return callUserFunction(request);
	}

	@POST
	public Response homePost(@Context ContainerRequestContext request) {
		return callUserFunction(request);
	}

	@PUT
	public Response homePut(@Context ContainerRequestContext request) {
		return callUserFunction(request);
	}

	@DELETE
	public Response homeDelete(@Context ContainerRequestContext request) {
		return callUserFunction(request);
	}

	@Path("v2/specialize")
	@POST
	public Response specialize(FunctionLoadRequest req) {

		long startTime = System.nanoTime();
		if (req == null || req.getFilepath() == null || !new File(req.getFilepath()).isFile()) {
			return Response.status(Response.Status.BAD_REQUEST).entity("Function JAR not found").build();
		}
		String entryPoint = req.getFunctionName();
		if (entryPoint == null || entryPoint.isBlank()) {
			return Response.status(Response.Status.BAD_REQUEST).entity("Entrypoint class is missing in the function").build();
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
			return Response.status(Response.Status.BAD_REQUEST).entity("Error loading function entry point or dependent class").build();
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
		return Response.status(Response.Status.OK).entity("Done").build();
	}

	private Response callUserFunction(ContainerRequestContext httpRequest) {
		if (fn == null) {
			return Response.status(Response.Status.BAD_REQUEST).entity("Container not specialized").build();
		} else {
			return fn.call(httpRequest, null);
		}
	}
}
