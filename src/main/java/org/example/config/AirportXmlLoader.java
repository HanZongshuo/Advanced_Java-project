/*
 *Team members:
 * Zongshuo Han 2026248002
 * Yuxuan Ma 2026248004
 * Qing Wang 2026248075
 */
package org.example.config;

import java.io.IOException;
import java.io.InputStream;
import java.net.URL;
import java.util.ArrayList;
import java.util.List;
import javax.xml.XMLConstants;
import javax.xml.parsers.DocumentBuilder;
import javax.xml.parsers.DocumentBuilderFactory;
import javax.xml.parsers.ParserConfigurationException;
import javax.xml.validation.SchemaFactory;
import org.w3c.dom.Element;
import org.w3c.dom.NodeList;
import org.xml.sax.SAXException;
import org.xml.sax.SAXParseException;
import org.xml.sax.helpers.DefaultHandler;

public final class AirportXmlLoader {
    public AirportOverview load(InputStream input) throws IOException {
        try {
            Element root = newDocumentBuilder().parse(input).getDocumentElement();
            NodeList zoneElements = root.getElementsByTagName("zone");
            List<AirportOverview.Zone> zones = new ArrayList<>();
            for (int index = 0; index < zoneElements.getLength(); index++) {
                Element zone = (Element) zoneElements.item(index);
                zones.add(new AirportOverview.Zone(zone.getAttribute("id"),
                        readCount(zone, "lanes"), readCount(zone, "spotsPerLane")));
            }
            return new AirportOverview(root.getAttribute("id"), root.getAttribute("name"),
                    readCount(root, "terminalCount"), zones);
        } catch (SAXParseException e) {
            throw new IOException("Airport XML line " + e.getLineNumber() + ", column "
                    + e.getColumnNumber() + ": " + e.getMessage(), e);
        } catch (ParserConfigurationException | SAXException e) {
            throw new IOException("Could not initialize the airport XML parser: " + e.getMessage(), e);
        }
    }

    private static int readCount(Element element, String attribute) {
        return Integer.parseInt(element.getAttribute(attribute));
    }

    private DocumentBuilder newDocumentBuilder() throws IOException, SAXException, ParserConfigurationException {
        URL schema = AirportXmlLoader.class.getResource("/airport.xsd");
        if (schema == null) {
            throw new IOException("Missing airport.xsd on the classpath");
        }
        SchemaFactory schemaFactory = SchemaFactory.newInstance(XMLConstants.W3C_XML_SCHEMA_NS_URI);
        schemaFactory.setProperty(XMLConstants.ACCESS_EXTERNAL_DTD, "");
        schemaFactory.setProperty(XMLConstants.ACCESS_EXTERNAL_SCHEMA, "");

        DocumentBuilderFactory factory = DocumentBuilderFactory.newInstance();
        factory.setNamespaceAware(true);
        factory.setFeature(XMLConstants.FEATURE_SECURE_PROCESSING, true);
        factory.setFeature("http://apache.org/xml/features/disallow-doctype-decl", true);
        factory.setAttribute(XMLConstants.ACCESS_EXTERNAL_DTD, "");
        factory.setAttribute(XMLConstants.ACCESS_EXTERNAL_SCHEMA, "");
        factory.setSchema(schemaFactory.newSchema(schema));

        DocumentBuilder builder = factory.newDocumentBuilder();
        builder.setErrorHandler(new DefaultHandler() {
            @Override
            public void error(SAXParseException error) throws SAXException {
                throw error;
            }
        });
        return builder;
    }
}
