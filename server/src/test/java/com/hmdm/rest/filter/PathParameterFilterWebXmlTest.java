package com.hmdm.rest.filter;

import org.junit.Assert;
import org.junit.Test;
import org.w3c.dom.Document;
import org.w3c.dom.Element;
import org.w3c.dom.NodeList;
import org.xml.sax.InputSource;

import javax.xml.XMLConstants;
import javax.xml.parsers.DocumentBuilder;
import javax.xml.parsers.DocumentBuilderFactory;
import java.io.File;
import java.io.StringReader;

/**
 * <p>Tests that <code>web.xml</code> maps {@link PathParameterFilter} to every path before the Guice filter. The
 * container runs filters in the order of their <code>filter-mapping</code> elements, so the path parameter check
 * must come first: the Guice filter applies the authentication filters.</p>
 */
public class PathParameterFilterWebXmlTest {

    private static final File WEB_XML = new File("src/main/webapp/WEB-INF/web.xml");

    @Test
    public void pathParameterFilterIsMappedToAllPathsBeforeGuiceFilter() throws Exception {
        NodeList mappings = parse(WEB_XML).getElementsByTagName("filter-mapping");

        int pathParameterIndex = -1;
        int guiceIndex = -1;
        for (int i = 0; i < mappings.getLength(); i++) {
            Element mapping = (Element) mappings.item(i);
            String name = text(mapping, "filter-name");
            if ("PathParameterFilter".equals(name) && "/*".equals(text(mapping, "url-pattern"))) {
                pathParameterIndex = i;
            } else if ("guice-filter".equals(name) && guiceIndex == -1) {
                guiceIndex = i;
            }
        }

        Assert.assertNotEquals("PathParameterFilter must be mapped to /*", -1, pathParameterIndex);
        Assert.assertNotEquals("guice-filter must be mapped", -1, guiceIndex);
        Assert.assertTrue("PathParameterFilter must be mapped before guice-filter", pathParameterIndex < guiceIndex);
    }

    @Test
    public void pathParameterFilterIsDeclaredWithItsClass() throws Exception {
        NodeList filters = parse(WEB_XML).getElementsByTagName("filter");

        boolean declared = false;
        for (int i = 0; i < filters.getLength(); i++) {
            Element filter = (Element) filters.item(i);
            if ("PathParameterFilter".equals(text(filter, "filter-name"))) {
                Assert.assertEquals(PathParameterFilter.class.getName(), text(filter, "filter-class"));
                declared = true;
            }
        }
        Assert.assertTrue("PathParameterFilter must be declared", declared);
    }

    /**
     * <p>Parses the file with external entities off. The file declares the servlet 2.3 DTD by URL; the parser keeps
     * the DOCTYPE but never loads the DTD.</p>
     */
    private static Document parse(File file) throws Exception {
        DocumentBuilderFactory factory = DocumentBuilderFactory.newInstance();
        factory.setFeature(XMLConstants.FEATURE_SECURE_PROCESSING, true);
        factory.setFeature("http://xml.org/sax/features/external-general-entities", false);
        factory.setFeature("http://xml.org/sax/features/external-parameter-entities", false);
        factory.setFeature("http://apache.org/xml/features/nonvalidating/load-external-dtd", false);
        factory.setXIncludeAware(false);
        factory.setExpandEntityReferences(false);
        factory.setValidating(false);

        DocumentBuilder builder = factory.newDocumentBuilder();
        builder.setEntityResolver((publicId, systemId) -> new InputSource(new StringReader("")));
        return builder.parse(file);
    }

    private static String text(Element parent, String tagName) {
        NodeList children = parent.getElementsByTagName(tagName);
        return children.getLength() == 0 ? null : children.item(0).getTextContent().trim();
    }
}
