import java.io.*;
import java.nio.file.*;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.*;

public class LibraryBookTracker {

    private static final DateTimeFormatter TS =
            DateTimeFormatter.ofPattern("yyyy-MM-dd'T'HH:mm:ss");

    
    private static class SharedData {
        Path catalogPath;
        Path errorsLogPath;
        String catalogArg;
        String opArg;

        List<Book> books = new ArrayList<>();

        int validRecords = 0;
        int errors = 0;
        int searchResults = 0;
        int booksAdded = 0;
    }

    
    private static class LoadResult {
        List<Book> books = new ArrayList<>();
        int validRecords = 0;
        int errors = 0;
    }

    
    private static class FileReaderTask implements Runnable {
        private final SharedData shared;

        FileReaderTask(SharedData shared) {
            this.shared = shared;
        }

        @Override
        public void run() {
            try {
                
                if (!shared.catalogArg.endsWith(".txt")) {
                    throw new InvalidFileNameException("First argument does not end with .txt: " + shared.catalogArg);
                }

                shared.catalogPath = Paths.get(shared.catalogArg).toAbsolutePath();
                Path parent = shared.catalogPath.getParent();

                if (parent != null) Files.createDirectories(parent);
                if (!Files.exists(shared.catalogPath)) Files.createFile(shared.catalogPath);

                shared.errorsLogPath = (parent == null) ? Paths.get("errors.log") : parent.resolve("errors.log");

                
                LoadResult load = loadCatalog(shared.catalogPath, shared.errorsLogPath);
                shared.books = load.books;
                shared.validRecords = load.validRecords;
                shared.errors = load.errors;

            } catch (BookCatalogException ex) {
                shared.errors++;
                System.out.println("ERROR: " + ex.getClass().getSimpleName() + ": " + ex.getMessage());
                if (shared.errorsLogPath != null) {
                    logInvalidOperation(shared.errorsLogPath, "FILE_THREAD", ex);
                }
            } catch (IOException ex) {
                shared.errors++;
                System.out.println("ERROR: IOException: " + ex.getMessage());
                if (shared.errorsLogPath != null) {
                    logInvalidOperation(shared.errorsLogPath, "FILE_THREAD", ex);
                }
            }
        }
    }

    
    private static class OperationAnalyzerTask implements Runnable {
        private final SharedData shared;

        OperationAnalyzerTask(SharedData shared) {
            this.shared = shared;
        }

        @Override
        public void run() {
            try {
                String opArg = shared.opArg;

                if (is13DigitISBN(opArg)) {
                    List<Book> matches = findByIsbn(shared.books, opArg);
                    if (matches.size() > 1) {
                        throw new DuplicateISBNException("More than one book with ISBN: " + opArg);
                    }

                    printHeader();
                    if (matches.size() == 1) {
                        printBook(matches.get(0));
                        shared.searchResults = 1;
                    } else {
                        shared.searchResults = 0;
                    }

                } else if (looksLikeNewRecord(opArg)) {
                    try {
                        Book newBook = parseAndValidateBook(opArg);
                        shared.books.add(newBook);

                        shared.books.sort(Comparator.comparing(b -> b.getTitle().toLowerCase()));

                        try {
                            writeCatalog(shared.catalogPath, shared.books);
                        } catch (IOException e) {
                            shared.errors++;
                            logInvalidOperation(shared.errorsLogPath, shared.opArg, e);
                        }

                        printHeader();
                        printBook(newBook);

                        shared.booksAdded = 1;

                    } catch (BookCatalogException ex) {
                        shared.errors++;
                        logInvalidOperation(shared.errorsLogPath, opArg, ex);
                    }

                } else {
                    String keyword = opArg.toLowerCase();
                    List<Book> matches = new ArrayList<>();
                    for (Book b : shared.books) {
                        if (b.getTitle().toLowerCase().contains(keyword)) {
                            matches.add(b);
                        }
                    }

                    printHeader();
                    for (Book b : matches) {
                        printBook(b);
                    }
                    shared.searchResults = matches.size();
                }

            } catch (BookCatalogException ex) {
                shared.errors++;
                System.out.println("ERROR: " + ex.getClass().getSimpleName() + ": " + ex.getMessage());
                if (shared.errorsLogPath != null) {
                    logInvalidOperation(shared.errorsLogPath, shared.opArg, ex);
                }
            } finally {
                System.out.println();
                System.out.println("Number of valid records processed from the catalog file: " + shared.validRecords);
                System.out.println("Number of search results: " + shared.searchResults);
                System.out.println("Number of books added: " + shared.booksAdded);
                System.out.println("Number of errors encountered: " + shared.errors);
                System.out.println("Thank you for using the Library Book Tracker.");
            }
        }
    }

    
    public static void main(String[] args) throws InterruptedException {
        if (args.length < 2) {
            System.out.println("ERROR: InsufficientArgumentsException: Fewer than two command-line arguments (args.length < 2).");
            System.out.println("Thank you for using the Library Book Tracker.");
            return;
        }

        SharedData shared = new SharedData();
        shared.catalogArg = args[0];
        shared.opArg = args[1];

        Thread fileThread = new Thread(new FileReaderTask(shared));
        Thread opThread = new Thread(new OperationAnalyzerTask(shared));

        fileThread.start();
        fileThread.join();   

        opThread.start();
        opThread.join();     
    }

    

    private static LoadResult loadCatalog(Path catalogPath, Path errorsLogPath) throws IOException {
        LoadResult res = new LoadResult();
        try (BufferedReader br = Files.newBufferedReader(catalogPath)) {
            String line;
            while ((line = br.readLine()) != null) {
                String raw = line;
                if (raw.trim().isEmpty()) continue;

                try {
                    Book b = parseAndValidateBook(raw);
                    res.books.add(b);
                    res.validRecords++;
                } catch (BookCatalogException ex) {
                    res.errors++;
                    logInvalidLine(errorsLogPath, raw, ex);
                }
            }
        }

        res.books.sort(Comparator.comparing(b -> b.getTitle().toLowerCase()));
        return res;
    }

    private static void writeCatalog(Path catalogPath, List<Book> books) throws IOException {
        try (BufferedWriter bw = Files.newBufferedWriter(catalogPath)) {
            for (Book b : books) {
                bw.write(b.toCatalogLine());
                bw.newLine();
            }
        }
    }

    private static Book parseAndValidateBook(String line) throws BookCatalogException {
        String[] parts = line.split(":", -1);
        if (parts.length != 4) {
            throw new MalformedBookEntryException("Book entry must have exactly 4 fields separated by ':'");
        }

        String title = parts[0].
        trim();
        String author = parts[1].trim();
        String isbn = parts[2].trim();
        String copiesStr = parts[3].trim();

        if (title.isEmpty()) throw new MalformedBookEntryException("Title is empty");
        if (author.isEmpty()) throw new MalformedBookEntryException("Author is empty");
        if (!is13DigitISBN(isbn)) {
            throw new InvalidISBNException("ISBN is not exactly 13 digits or contains non-numeric characters");
        }

        int copies;
        try {
            copies = Integer.parseInt(copiesStr);
        } catch (NumberFormatException nfe) {
            throw new MalformedBookEntryException("Copies is not an integer");
        }
        if (copies <= 0) throw new MalformedBookEntryException("Copies must be greater than 0");

        return new Book(title, author, isbn, copies);
    }

    private static boolean is13DigitISBN(String s) {
        return s != null && s.matches("\\d{13}");
    }

    private static boolean looksLikeNewRecord(String s) {
        if (s == null) return false;
        int count = 0;
        for (char c : s.toCharArray()) if (c == ':') count++;
        return count == 3;
    }

    private static List<Book> findByIsbn(List<Book> books, String isbn) {
        List<Book> matches = new ArrayList<>();
        for (Book b : books) {
            if (b.getIsbn().equals(isbn)) matches.add(b);
        }
        return matches;
    }

    private static void printHeader() {
        System.out.printf("%-30s %-20s %-15s %5s%n", "Title", "Author", "ISBN", "Copies");
    }

    private static void printBook(Book b) {
        System.out.printf("%-30s %-20s %-15s %5d%n",
                b.getTitle(), b.getAuthor(), b.getIsbn(), b.getCopies());
    }

    private static void logInvalidLine(Path errorsLogPath, String badLine, Exception ex) {
        String ts = LocalDateTime.now().format(TS);
        String msg = "[" + ts + "] INVALID LINE: \"" + badLine + "\" - "
                + ex.getClass().getSimpleName() + ": " + ex.getMessage();
        appendLog(errorsLogPath, msg);
    }

    private static void logInvalidOperation(Path errorsLogPath, String badOp, Exception ex) {
        String ts = LocalDateTime.now().format(TS);
        String msg = "[" + ts + "] INVALID OPERATION: \"" + badOp + "\" - "
                + ex.getClass().getSimpleName() + ": " + ex.getMessage();
        appendLog(errorsLogPath, msg);
    }

    private static void appendLog(Path errorsLogPath, String line) {
        try {
            Path parent = errorsLogPath.toAbsolutePath().getParent();
            if (parent != null) Files.createDirectories(parent);
        } catch (Exception ignored) {}

        try (BufferedWriter bw = new BufferedWriter(new FileWriter(errorsLogPath.toFile(), true))) {
            bw.write(line);
            bw.newLine();
        } catch (IOException ignored) {}
    }
}